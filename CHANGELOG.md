# Histórico de versões

## 0.4.0
- Adicionado `PhoneController` para consultar contatos localmente no Android.
- Adicionada solicitação de `READ_CONTACTS` somente quando um comando de contato é utilizado.
- Adicionados comandos de busca de contato e consulta de número.
- Nomes iguais ou vários telefones da mesma pessoa viram opções numeradas, com tipo (celular, casa, trabalho) e final do número. A Kurumi não escolhe um contato arbitrariamente.
- Dá para escolher dizendo "opção 2", "o celular" ou tocando na opção.
- A ligação pede confirmação na própria Kurumi. Só então abre `Intent.ACTION_DIAL` com o número preenchido. Não há permissão `CALL_PHONE`: a chamada não começa sozinha.
- Comandos de contato recebidos durante a escuta em segundo plano não leem a agenda nem abrem o discador. É preciso repetir o pedido com a Kurumi em primeiro plano.
- Mantidas as funcionalidades existentes da versão 0.3.0.

## 0.3.0
- Centralização da interpretação e execução dos comandos em `CommandEngine`.
