# Frente 1 – Containerização

Base de referência: merge `5d03a33` de 01/12/2026. Arquivos novos, sem alterações no Java, no frontend existente ou nas migrações. Verificar conflitos com a main antes de copiar.

## Teste local

No terminal PowerShell, na raiz do clone:

```powershell
docker compose config --quiet
docker compose up -d --build
docker compose ps
docker compose logs --tail=80 paciente-service agenda-service api-gateway frontend
```

Após a inicialização dos serviços Java, abrir http://localhost:5500 (login de desenvolvimento `admin` / `admin`). Cadastrar paciente fictício, consultar disponibilidade para uma data futura que não seja domingo, agendar e listar consultas. Testar persistência com `docker compose restart paciente-service agenda-service` e repetir a consulta. Aguardar os serviços iniciarem entre testes. Para conferir o banco:

```powershell
docker compose exec -T postgres psql -U postgres -d clinica_t2 -c "SELECT id, nome FROM pacientes;"
docker compose exec -T postgres psql -U postgres -d clinica_t2 -c "SELECT id, protocolo, data, horario FROM consultas;"
docker compose down
```

`down` mantém o volume. Não usar `down -v` salvo para reset intencional. Credenciais do compose são apenas locais e fictícias. Não usar dados pessoais reais.

## Publicação

Confirmar região e nome do repositório com o responsável pelo Cloud Run. Padrão proposto: `us-central1`, `clinica`, projeto `sistemas-distribuidos-ufg`. Criar o repositório Docker no Artifact Registry se não existir (requer permissão). Fazer commit dos arquivos e incorporar as alterações dos colegas antes do build final. Não publicar credenciais.

```powershell
gcloud.cmd auth login
gcloud.cmd config set project sistemas-distribuidos-ufg
gcloud.cmd artifacts repositories list --project=sistemas-distribuidos-ufg
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\build-images.ps1 -Region us-central1 -Repository clinica -Push
```

O script compila quatro imagens Linux AMD64, usa tag baseada no commit e publica somente com `-Push`. Sem `-Push` gera apenas imagens locais. O repositório precisa existir antes. O script falha se houver alterações Git não commitadas na publicação. Confirme as imagens e tags no console; envie os quatro caminhos ao responsável pelo deploy. Não altera Cloud Run nem Cloud SQL.

## Contrato para o deploy

Todos os contêineres escutam `PORT` (padrão 8080). O frontend recebe `API_URL` (origem HTTPS do Gateway, sem `/api/v1`), e gera `config.js` no startup. Gateway recebe `CORS_ALLOWED_ORIGINS`, `PACIENTE_GRPC_TARGET`, `AGENDA_GRPC_TARGET`, `PACIENTE_GRPC_TLS`, `AGENDA_GRPC_TLS`, `APP_USERNAME`, `APP_PASSWORD`, `JWT_SECRET` e demais configurações do código. Agenda recebe também o destino de paciente; agenda/paciente recebem `DB_URL`, `DB_USER`, `DB_PASSWORD`. Configurar HTTP/2 nos serviços gRPC, TLS nos clientes para o endpoint Cloud Run na porta 443 e autorização entre serviços conforme a Frente 2. Credenciais devem ser definidas externamente, nunca na imagem. A conexão com o Cloud SQL (Cloud SQL Connector + conexão no painel do Cloud Run) foi configurada pela Frente 2; os serviços são públicos, como pede o enunciado, sem autenticação IAM entre eles.

## Status

- Build das quatro imagens concluido com sucesso.
- Cinco conteineres executados localmente via Docker Compose.
- Login, cadastro, agendamento e consultas validados.
- Persistencia comprovada diretamente no PostgreSQL.
- Imagens publicadas no Artifact Registry em us-central1.
- Tag inicial: d2f8cff0977a (antes da resiliencia).
- Tag final, com resiliencia, publicada e implantada no Cloud Run: e779b0d8a9d2.

| Componente | Tamanho do conteudo |
|---|---:|
| Paciente Service | 194,95 MB |
| Agenda Service | 195,02 MB |
| API Gateway | 136,36 MB |
| Frontend | 28,83 MB |

A configuracao e implantacao dos servicos no Cloud Run (Frente 2) estao concluidas:
URLs, variaveis e conexao com o Cloud SQL na secao "Implantação no Google Cloud (Cloud Run)" do README.