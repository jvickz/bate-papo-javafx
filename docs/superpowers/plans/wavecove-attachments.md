# Anexos no Wave Cove

- [x] Transferir JPEG, PNG e MP4 por HTTP autenticado. O WebSocket divulga nome e ID no canal. Revalidar a sessão após ler o arquivo, limitar memória e expirar anexos após 30 minutos.
- [x] Anunciar o recurso aos clientes. Permitir selecionar e enviar pelo compositor, visualizar fotos na conversa e salvar fotos ou vídeos.
- [x] Testar envio, recuperação, isolamento entre canais, limites, expiração e troca de canal durante o envio. Gerar o pacote Windows de teste.

A suíte e os testes focados passaram no Windows. O pacote 1.6.0 está em `dist/20261117-143816`. O servidor público foi atualizado com o commit `7e62095` e respondeu à verificação de saúde. O teste de transferência entre clientes usou o servidor local. O teste público verificou a recusa de pedidos sem sessão.
