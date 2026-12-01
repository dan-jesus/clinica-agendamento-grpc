// Endereço do API Gateway. O frontend roda separado, então a API fica em outra origem.
// No Cloud Run, o contêiner do frontend gera este arquivo a partir da variável API_URL.
window.APP_CONFIG = { apiUrl: 'http://localhost:8080' };
