# Clínica Sorriso Pleno — Agendamento com microsserviços gRPC no Cloud Run

Sistema de agendamento de consultas de uma clínica odontológica, construído para a disciplina de Sistemas Distribuídos.

**Fluxo geral:** Frontend (HTML/CSS/JS) → **API Gateway** (REST/JSON + JWT) → **2 microsserviços gRPC** (paciente e agenda) → **PostgreSQL**. Todos os componentes rodam em **serviços gerenciados do Google Cloud** (Cloud Run e Cloud SQL), empacotados em contêineres publicados no Artifact Registry. Nenhum serviço roda em VM.

![Arquitetura](docs/arquitetura.svg)

## Sumário

1. [Arquitetura](#arquitetura)
2. [Contratos gRPC](#contratos-grpc)
3. [API REST](#api-rest)
4. [Tolerância a falhas](#tolerância-a-falhas)
5. [Banco de dados](#banco-de-dados)
6. [Requisitos e build](#requisitos-e-build)
7. [Execução local](#execução-local)
8. [Implantação no Google Cloud (Cloud Run)](#implantação-no-google-cloud-cloud-run)
9. [Roteiro de demonstração (15 min)](#roteiro-de-demonstração-15-min)
10. [Equipe](#equipe)
11. [Estrutura do repositório](#estrutura-do-repositório)

---

## Arquitetura

```mermaid
flowchart LR
    B["Navegador"]
    subgraph GCP["Google Cloud - serviços gerenciados (us-central1)"]
        F["frontend<br/>Cloud Run (nginx)"]
        G["api-gateway<br/>Cloud Run (Spring Boot)<br/>JWT, CORS, validação, JSON <-> Protobuf"]
        A["agenda-service<br/>Cloud Run (gRPC, HTTP/2)"]
        P["paciente-service<br/>Cloud Run (gRPC, HTTP/2)"]
        subgraph SQL["Cloud SQL - PostgreSQL 18 (clinica_t2)"]
            TC[("consultas")]
            TP[("pacientes")]
        end
    end
    B -- "HTTPS (páginas)" --> F
    B -- "HTTPS REST/JSON + JWT" --> G
    G -- "gRPC + TLS :443" --> A
    G -- "gRPC + TLS :443" --> P
    A -- "gRPC + TLS: BuscarPaciente" --> P
    A -- "JPA + Cloud SQL Connector" --> TC
    P -- "JPA + Cloud SQL Connector" --> TP
```

### Componentes

| Componente | Onde roda | Responsabilidade |
|---|---|---|
| `frontend/` | Cloud Run (nginx) | HTML/CSS/JS puros; fala **somente** com o Gateway. O endereço do Gateway vem da variável `API_URL`, gravada em `config.js` quando o contêiner inicia |
| `api-gateway` | Cloud Run (HTTP) | Autentica (JWT), libera CORS para o frontend, valida JSON, traduz JSON ↔ Protobuf, chama os serviços gRPC com retry e circuit breaker e converte status gRPC em HTTP |
| `agenda-service` | Cloud Run (gRPC, HTTP/2) | Grade de horários, agendamento e listagem de consultas (tabela `consultas`). Chama `PacienteService.BuscarPaciente` ao agendar |
| `paciente-service` | Cloud Run (gRPC, HTTP/2) | Cadastro e consulta de pacientes (tabela `pacientes`) |
| `contratos-grpc` | — | `agenda.proto` e `paciente.proto` (classes Java geradas, compartilhadas) |
| PostgreSQL | Cloud SQL | Banco `clinica_t2` na instância `banco-sd-2026` |

Localmente, os serviços Java usam as portas 8080 (gateway), 9090 (agenda) e 9091 (paciente). No Cloud Run, cada contêiner escuta a porta definida pela plataforma na variável `PORT` (8080).

### Por que REST na borda e gRPC por dentro?

- **REST/JSON na borda:** é o que o navegador entende nativamente (`fetch`), é fácil de testar com `curl` e é o padrão para clientes externos.
- **gRPC/Protobuf por dentro:** contrato fortemente tipado (`.proto`), serialização binária compacta, *deadlines* por chamada e status de erro padronizados.
- O **Gateway** é o único ponto de contato do frontend: concentra autenticação, validação e tradução de formatos. Os microsserviços só falam gRPC sobre HTTP/2, protocolo que o navegador não consegue usar diretamente.

### Fluxo de agendamento

```mermaid
sequenceDiagram
    autonumber
    participant F as Frontend
    participant G as API Gateway
    participant A as agenda-service
    participant P as paciente-service
    participant DB as PostgreSQL

    F->>G: POST /api/v1/consultas (JSON + Bearer JWT)
    G->>G: Valida JWT (filtro) e JSON (Bean Validation)
    G->>A: gRPC AgendarConsulta
    A->>A: Valida data, horário e grade
    A->>P: gRPC BuscarPaciente (deadline 1s, até 3 tentativas)
    P->>DB: SELECT em pacientes
    P-->>A: Paciente
    A->>DB: INSERT em consultas (unique data+horario)
    A-->>G: Consulta (protocolo AGD-XXXXXXXX)
    G-->>F: 201 Created + JSON
```

---

## Contratos gRPC

**`PacienteService`** (`paciente.proto`, porta 9091)

| RPC | Requisição → Resposta | Erros gRPC |
|---|---|---|
| `CadastrarPaciente` | `CadastrarPacienteRequest` → `Paciente` | `INVALID_ARGUMENT`, `ALREADY_EXISTS` (CPF duplicado) |
| `BuscarPaciente` | `BuscarPacienteRequest` → `Paciente` | `NOT_FOUND` |
| `ListarPacientes` | `ListarPacientesRequest` → `ListarPacientesResponse` | — |

**`AgendaService`** (`agenda.proto`, porta 9090)

| RPC | Requisição → Resposta | Erros gRPC |
|---|---|---|
| `ConsultarDisponibilidade` | `ConsultarDisponibilidadeRequest` → `ConsultarDisponibilidadeResponse` | `INVALID_ARGUMENT` |
| `AgendarConsulta` | `AgendarConsultaRequest` → `Consulta` | `INVALID_ARGUMENT`, `NOT_FOUND` (paciente), `ALREADY_EXISTS` (horário), `UNAVAILABLE`, `DEADLINE_EXCEEDED` |
| `ListarConsultas` | `ListarConsultasRequest` → `ListarConsultasResponse` | — |

Todas as chamadas gRPC têm *deadline* (Gateway: 5s; agenda → paciente: 1s por tentativa). Ver [Tolerância a falhas](#tolerância-a-falhas).

## API REST

Prefixo `/api/v1`. Todas as rotas exigem `Authorization: Bearer <token>`, exceto `POST /auth/login`. Corpo de erro sempre `{"message": "texto em português"}`.

| Método e rota | Corpo / parâmetros | Sucesso | Erros |
|---|---|---|---|
| `POST /auth/login` | `{"usuario","senha"}` | 200 `{"accessToken","tokenType":"Bearer","expiresIn":3600}` | 400 campos ausentes, 401 credencial errada |
| `GET /pacientes` | — | 200 `[Paciente]` | 401 |
| `GET /pacientes/{id}` | — | 200 `Paciente` | 401, 404 |
| `POST /pacientes` | `{"nome","cpf","telefone","email"}` | 201 `Paciente` + header `Location` | 400, 401, 409 CPF duplicado |
| `GET /agenda/disponibilidade?data=yyyy-MM-dd` | `data` obrigatório | 200 `{"data","horariosLivres":[...]}` | 400, 401 |
| `GET /consultas?data=yyyy-MM-dd` | `data` opcional | 200 `[Consulta]` | 400, 401 |
| `POST /consultas` | `{"pacienteId","procedimento","data","horario"}` | 201 `Consulta` | 400, 401, 404 paciente, 409 horário ocupado |

`procedimento` aceita `LIMPEZA`, `RESTAURACAO`, `CANAL`, `EXTRACAO`, `CLAREAMENTO`. Grade de horários: `09:00, 10:00, 11:00, 14:00, 15:00, 16:00, 17:00`, de segunda a sábado.

### Mapeamento gRPC → HTTP

Feito no Gateway por um `@RestControllerAdvice`:

| Status gRPC | HTTP |
|---|---|
| `INVALID_ARGUMENT` | 400 |
| `NOT_FOUND` | 404 |
| `ALREADY_EXISTS` | 409 |
| `UNAVAILABLE` | 503 |
| `DEADLINE_EXCEEDED` | 504 |
| demais | 500 |

**Quem gera o 401?** O filtro do Spring Security (resource server JWT), **antes** de a requisição chegar ao controller. Sem token, token inválido ou expirado → 401 sem nunca tocar nos microsserviços.

---

## Tolerância a falhas

Implementada com **Resilience4j** (módulos `retry` e `circuitbreaker`, uso programático) nas três chamadas entre serviços: Gateway → agenda, Gateway → paciente e agenda → paciente. Classe `ClienteResiliente` no Gateway e no agenda-service.

**Retry:** até 3 tentativas com backoff exponencial (espera de 500 ms e depois 1 s), só para falhas transitórias.

| Chamada | Repete em |
|---|---|
| Leituras: `BuscarPaciente`, `ListarPacientes`, `ConsultarDisponibilidade`, `ListarConsultas` | `UNAVAILABLE`, `DEADLINE_EXCEEDED` |
| Escritas: `CadastrarPaciente`, `AgendarConsulta` | só `UNAVAILABLE` (a requisição não chegou a ser processada) |
| Erros de negócio (`INVALID_ARGUMENT`, `NOT_FOUND`, `ALREADY_EXISTS`) | nunca |

**Circuit breaker** por serviço de destino (Gateway: `agenda` e `pacientes`; agenda: `pacientes`), aplicado por fora do retry, de modo que cada requisição conta uma vez. Nas últimas 5 requisições, com pelo menos 3 registradas, o circuito abre se 50% falharem. Fica aberto por 15 s, respondendo na hora sem contatar o serviço; depois libera 2 chamadas de teste (meio-aberto) e fecha se elas derem certo. Só `UNAVAILABLE` e `DEADLINE_EXCEEDED` contam como falha.

**Sem retry em cascata:** quando o paciente-service falha durante um agendamento, a agenda responde com o trailer gRPC `falha-dependencia: pacientes`. O Gateway não repete essa chamada e não a conta contra o circuito da agenda.

**Degradação graciosa:**

| Serviço fora do ar | Continua funcionando | Responde 503 |
|---|---|---|
| paciente-service | ver horários, listar consultas | cadastrar/listar pacientes, agendar |
| agenda-service | cadastrar/listar pacientes | ver horários, listar consultas, agendar |

Mensagem do 503: "Serviço de pacientes (ou de agenda) temporariamente indisponível. Tente novamente em instantes."

**Coerência dos tempos:** o pior caso da agenda esperando o paciente é 1 s + 0,5 s + 1 s + 1 s + 1 s = 4,5 s, abaixo dos 5 s que o Gateway espera pela agenda. Além disso, o gRPC propaga o deadline do Gateway para a chamada agenda → paciente.

**Falha simulada (`FALHA_TAXA`):** no paciente-service e no agenda-service, um interceptor gRPC responde `UNAVAILABLE` em `FALHA_TAXA`% das chamadas (0 a 100, padrão 0) antes de executar qualquer lógica. Com 50, o retry salva quase todas as requisições; com 100, o serviço fica efetivamente fora e o circuito abre.

**Logs:** cada tentativa de retry, cada mudança de estado do circuito (FECHADO → ABERTO → MEIO-ABERTO → FECHADO) e cada falha simulada são registradas com o prefixo `[RESILIENCIA]`. No Cloud Logging, basta buscar por `RESILIENCIA`.

---

## Banco de dados

- Um único PostgreSQL (Cloud SQL, instância `banco-sd-2026`), database **`clinica_t2`**, com duas tabelas: `pacientes` e `consultas`.
- Cada serviço acessa **apenas a sua tabela** (`paciente-service` → `pacientes`, `agenda-service` → `consultas`). Não há chave estrangeira entre elas: a ligação é feita via gRPC (`BuscarPaciente`), e a consulta guarda uma cópia de `paciente_nome`.
- Scripts de criação das tabelas: `paciente-service/src/main/resources/db/migration/V1__criar_tabela_pacientes.sql` e `agenda-service/src/main/resources/db/migration/V1__criar_tabela_consultas.sql`. Em execução, o JPA/Hibernate mantém o esquema (`spring.jpa.hibernate.ddl-auto=update`), compatível com esses scripts.
- Restrição única `(data, horario)` em `consultas`: impede dois agendamentos no mesmo horário, mesmo em chamadas concorrentes. O CPF também é único em `pacientes`.

## Requisitos e build

- **JDK 21** (o Maven Wrapper `mvnw` já está incluso; não é preciso instalar Maven).
- Um PostgreSQL acessível.

```bash
./mvnw clean package -DskipTests
```

Gera os jars:

- `paciente-service/target/paciente-service-2.0.0-SNAPSHOT.jar`
- `agenda-service/target/agenda-service-2.0.0-SNAPSHOT.jar`
- `api-gateway/target/api-gateway-2.0.0-SNAPSHOT.jar`

## Execução local

### Variáveis de ambiente

| Variável | Quem usa | Padrão (desenvolvimento) |
|---|---|---|
| `DB_URL` | paciente, agenda | `jdbc:postgresql://localhost:5432/clinica_t2` |
| `DB_USER` | paciente, agenda | `postgres` |
| `DB_PASSWORD` | paciente, agenda | vazio |
| `PORT` | todos | definida pelo Cloud Run (8080); tem prioridade sobre `GRPC_PORT`/`SERVER_PORT` |
| `GRPC_PORT` | paciente (9091), agenda (9090) | 9091 / 9090 |
| `PACIENTE_GRPC_TARGET` | agenda, gateway | `static://localhost:9091` |
| `AGENDA_GRPC_TARGET` | gateway | `static://localhost:9090` |
| `PACIENTE_GRPC_TLS` / `AGENDA_GRPC_TLS` | agenda, gateway | `false` (no Cloud Run: `true`) |
| `GRPC_DEADLINE` | gateway | `5s` |
| `SERVER_PORT` | gateway | `8080` |
| `CORS_ALLOWED_ORIGINS` | gateway | `http://localhost:5500,http://127.0.0.1:5500` |
| `API_URL` | frontend (contêiner) | `http://localhost:8080` |
| `APP_USERNAME` / `APP_PASSWORD` | gateway | `admin` / `admin` |
| `JWT_SECRET` | gateway | segredo didático (32+ bytes) |
| `JWT_EXPIRATION_SECONDS` | gateway | `3600` |
| `PACIENTE_GRPC_DEADLINE` | agenda | `1s` (prazo de cada tentativa ao paciente-service) |
| `RETRY_TENTATIVAS` | gateway, agenda | `3` |
| `RETRY_ESPERA_INICIAL` | gateway, agenda | `500ms` |
| `RETRY_MULTIPLICADOR` | gateway, agenda | `2` |
| `CIRCUITO_JANELA` | gateway, agenda | `5` (requisições consideradas) |
| `CIRCUITO_MINIMO_CHAMADAS` | gateway, agenda | `3` |
| `CIRCUITO_TAXA_FALHA` | gateway, agenda | `50` (%) |
| `CIRCUITO_TEMPO_ABERTO` | gateway, agenda | `15s` |
| `CIRCUITO_CHAMADAS_MEIO_ABERTO` | gateway, agenda | `2` |
| `FALHA_TAXA` | paciente, agenda | `0` (desligado; 0 a 100 = % de chamadas que falham de propósito) |

### Três terminais

Crie antes o database: `CREATE DATABASE clinica_t2;`

```bash
# Terminal 1 - paciente-service (gRPC 9091)
export DB_URL=jdbc:postgresql://localhost:5432/clinica_t2 DB_USER=postgres DB_PASSWORD=sua_senha
java -jar paciente-service/target/paciente-service-2.0.0-SNAPSHOT.jar

# Terminal 2 - agenda-service (gRPC 9090)
export DB_URL=jdbc:postgresql://localhost:5432/clinica_t2 DB_USER=postgres DB_PASSWORD=sua_senha
java -jar agenda-service/target/agenda-service-2.0.0-SNAPSHOT.jar

# Terminal 3 - api-gateway (HTTP 8080)
java -jar api-gateway/target/api-gateway-2.0.0-SNAPSHOT.jar
```

O frontend é servido à parte: sirva a pasta `frontend/` em `http://localhost:5500` (por exemplo, com a extensão Live Server do VS Code) e faça login com `admin` / `admin`. O `frontend/config.js` já aponta para o Gateway em `http://localhost:8080`.

### Com Docker Compose

`docker compose up -d --build` sobe os quatro contêineres e um PostgreSQL local. Frontend em <http://localhost:5500>. Detalhes em [`FRENTE1-DOCKER.md`](FRENTE1-DOCKER.md).

---

## Implantação no Google Cloud (Cloud Run)

Toda a aplicação roda em **serviços gerenciados** no projeto `sistemas-distribuidos-ufg`, região `us-central1`. A VM do Compute Engine usada nas etapas anteriores foi **excluída**.

| Componente | Serviço gerenciado | URL pública (HTTPS) |
|---|---|---|
| Frontend | Cloud Run `frontend` | <https://frontend-967284003807.us-central1.run.app> |
| API Gateway | Cloud Run `api-gateway` | <https://api-gateway-967284003807.us-central1.run.app> |
| Serviço de Agenda | Cloud Run `agenda-service` | <https://agenda-service-967284003807.us-central1.run.app> |
| Serviço de Pacientes | Cloud Run `paciente-service` | <https://paciente-service-967284003807.us-central1.run.app> |
| Banco de dados | Cloud SQL `banco-sd-2026` (PostgreSQL 18) | sem URL pública; acesso pelo Cloud SQL Connector |
| Imagens | Artifact Registry `us-central1-docker.pkg.dev/sistemas-distribuidos-ufg/clinica` | tag implantada: `e779b0d8a9d2` |
| Logs | Cloud Logging | console do GCP |

### 1. Imagens (Artifact Registry)

Cada componente tem um `Dockerfile` multi-stage próprio (build com Maven/JDK, execução só com JRE; frontend com nginx). O script `scripts/build-images.ps1` gera as quatro imagens `linux/amd64`, usa o commit como tag e, com `-Push`, publica no repositório `clinica`. Passo a passo em [`FRENTE1-DOCKER.md`](FRENTE1-DOCKER.md).

### 2. Banco de dados (Cloud SQL)

- Instância `banco-sd-2026`, database `clinica_t2`, usuário `postgres`.
- Os serviços **não** dependem de IP liberado: usam o **Cloud SQL Java Connector** (dependência `postgres-socket-factory`) e a opção **Conexões do Cloud SQL** do Cloud Run, autenticando-se pela conta de serviço do Cloud Run, que tem o papel **Cliente do Cloud SQL**. Nenhum IP do Cloud Run precisa estar nas redes autorizadas da instância (e os IPs da antiga VM foram removidos).
- `DB_URL` usado no Cloud Run:

```
jdbc:postgresql:///clinica_t2?cloudSqlInstance=sistemas-distribuidos-ufg:us-central1:banco-sd-2026&socketFactory=com.google.cloud.sql.postgres.SocketFactory&unixSocketPath=/cloudsql/sistemas-distribuidos-ufg:us-central1:banco-sd-2026/.s.PGSQL.5432
```

### 3. Serviços no Cloud Run

Configuração comum: imagem do Artifact Registry, região `us-central1`, entrada **Todos** (acesso público), porta do contêiner `8080`, escalonamento automático.

| Serviço | HTTP/2 de ponta a ponta | Conexão Cloud SQL | Instâncias (mín./máx.) | Memória |
|---|---|---|---|---|
| `paciente-service` | **sim** (gRPC) | `banco-sd-2026` | 1 / 2 | 1 GiB |
| `agenda-service` | **sim** (gRPC) | `banco-sd-2026` | 1 / 2 | 1 GiB |
| `api-gateway` | não (HTTP/1.1) | — | 1 / 2 | 1 GiB |
| `frontend` | não | — | 0 / 2 | 512 MiB |

O mínimo de 1 instância nos serviços Java evita a partida a frio (vários segundos), que estouraria o prazo de 1 s da chamada agenda → paciente.

### 4. Variáveis de ambiente (definidas no painel do Cloud Run)

| Serviço | Variável | Valor |
|---|---|---|
| paciente, agenda | `DB_URL` | o valor acima |
| paciente, agenda | `DB_USER` / `DB_PASSWORD` | usuário e senha do banco (só no painel) |
| agenda | `PACIENTE_GRPC_TARGET` | `static://paciente-service-967284003807.us-central1.run.app:443` |
| agenda | `PACIENTE_GRPC_TLS` | `true` |
| gateway | `PACIENTE_GRPC_TARGET` | `static://paciente-service-967284003807.us-central1.run.app:443` |
| gateway | `AGENDA_GRPC_TARGET` | `static://agenda-service-967284003807.us-central1.run.app:443` |
| gateway | `PACIENTE_GRPC_TLS` / `AGENDA_GRPC_TLS` | `true` |
| gateway | `CORS_ALLOWED_ORIGINS` | `https://frontend-967284003807.us-central1.run.app` |
| gateway | `JWT_SECRET` / `APP_PASSWORD` | segredo e senha de login (só no painel) |
| frontend | `API_URL` | `https://api-gateway-967284003807.us-central1.run.app` |
| paciente, agenda | `FALHA_TAXA` | `0` (aumentar só na demonstração de falhas) |

Senhas e segredos **não** ficam no repositório nem nas imagens.

### 5. Logs (Cloud Logging)

Tudo o que os contêineres escrevem na saída padrão vai para o Cloud Logging. No console: **Cloud Run → serviço → Observabilidade / Registros**, ou no **Explorador de registros** com o filtro:

```
resource.type="cloud_run_revision"
"RESILIENCIA"
```

### Problemas encontrados e soluções

| Sintoma | Causa | Solução |
|---|---|---|
| Contêiner não abre a porta 8080; log com `password authentication failed` | `DB_PASSWORD` diferente da senha do usuário `postgres` | corrigir o valor no painel (sem aspas nem espaços) |
| Login falha com "Não foi possível conectar ao servidor" | `CORS_ALLOWED_ORIGINS` cadastrado no frontend, e não no gateway | variável no `api-gateway` |
| Agendamento responde 503 "Serviço de pacientes temporariamente indisponível" | agenda sem `PACIENTE_GRPC_TARGET`, usando o padrão `localhost:9091` | endereço do paciente no Cloud Run, porta 443 e TLS |
| Serviço gRPC não responde | HTTP/2 de ponta a ponta desligado | ligar nos serviços gRPC (e deixar desligado no gateway) |

---

## Roteiro de demonstração (15 min)

| Tempo | O que mostrar | Resultado esperado |
|---|---|---|
| 0:00 – 2:00 | Contexto e diagrama `docs/arquitetura.svg` | Frontend → Gateway → gRPC → Cloud SQL, tudo gerenciado |
| 2:00 – 3:30 | Console GCP: **Cloud Run** com os 4 serviços, **Artifact Registry** com as imagens, **Compute Engine sem VMs** | Migração concluída |
| 3:30 – 4:30 | Painel de um serviço: variáveis de ambiente, conexão Cloud SQL, HTTP/2 | Configuração pelo painel |
| 4:30 – 5:30 | Abrir a URL do frontend e fazer **login** | Entra (JWT) |
| 5:30 – 7:00 | **Cadastrar paciente** | **201**; formulário inválido dá **400** |
| 7:00 – 8:30 | **Agendar** e repetir o mesmo horário | **201** com protocolo; depois **409** |
| 8:30 – 9:30 | **Cloud SQL Studio**: `SELECT * FROM pacientes;` e `SELECT * FROM consultas;` | Dados persistidos |
| 9:30 – 13:00 | **Falha**: `FALHA_TAXA` alto no `paciente-service`, agendar e mostrar os logs `[RESILIENCIA]` (retry, circuito ABERTO); voltar a `0` | Retry e circuit breaker no Cloud Logging |
| 13:00 – 15:00 | Conclusão e perguntas | — |

Antes de apresentar: iniciar a instância do Cloud SQL com antecedência e fazer um teste completo.

---

## Equipe

| Integrante | Matrícula | Responsabilidade na etapa final |
| --- | ---: | --- |
| Daniel Soares de Jesus | 202107006 | Resiliência (retry, circuit breaker, falha simulada) e scripts do banco |
| Matheus Felipe Araújo de Moraes | 202204398 | Implantação no Cloud Run e Cloud SQL, variáveis de ambiente e documentação |
| Murilo Bernardo | 202203524 | Contêineres (Dockerfiles multi-stage), build e publicação no Artifact Registry |

---

## Estrutura do repositório

```
.
├── pom.xml                  # POM pai (módulos, versões)
├── mvnw / mvnw.cmd          # Maven Wrapper
├── compose.yaml             # execução local com Docker Compose
├── FRENTE1-DOCKER.md        # build e publicação das imagens
├── scripts/build-images.ps1 # gera e publica as 4 imagens no Artifact Registry
├── contratos-grpc/          # agenda.proto e paciente.proto
├── paciente-service/        # gRPC, JPA (tabela pacientes), Dockerfile, script SQL
├── agenda-service/          # gRPC, JPA (tabela consultas), cliente resiliente do paciente-service, Dockerfile, script SQL
├── api-gateway/             # REST, JWT, CORS, retry/circuit breaker, mapeamento gRPC -> HTTP, Dockerfile
├── frontend/                # index.html, app.js, styles.css, config.js, Dockerfile (nginx)
└── docs/
    ├── especificacao.md     # especificação técnica
    └── arquitetura.svg      # diagrama de arquitetura (serviços gerenciados no GCP)
```
