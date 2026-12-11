# Compilar a Kurumi pelo celular usando GitHub Actions

Este projeto inclui `.github/workflows/android.yml`. O GitHub compila o APK na nuvem; não é necessário instalar Android Studio no celular.

## 1. Criar o repositório
1. Abra https://github.com/new no navegador do celular.
2. Dê o nome `KurumiAndroid`.
3. Escolha **Private** (recomendado) ou Public.
4. NÃO marque para adicionar README, `.gitignore` ou licença (o projeto já tem arquivos próprios).
5. Toque em **Create repository**.

## 2. Enviar os arquivos do projeto
1. Extraia `KurumiAndroid_MVP_0.3.0_GitHub.zip` no celular.
2. Abra o repositório recém-criado no navegador.
3. Use **Add file → Upload files**.
4. Selecione os arquivos e pastas que estão DENTRO da pasta `KurumiAndroid` extraída. É importante enviar também a pasta oculta `.github/workflows` e o arquivo `android.yml` dentro dela.
5. Faça o commit na branch `main`.

Se o seletor de arquivos do navegador não mostrar pastas ocultas ou não permitir selecionar diretórios, use o site em modo **Desktop**. Não envie somente o ZIP: o GitHub Actions precisa dos arquivos extraídos no repositório.

## 3. Acompanhar a compilação
1. Abra a aba **Actions** do repositório.
2. Se aparecer uma solicitação para habilitar workflows, confirme **I understand my workflows, go ahead and enable them**.
3. Abra **Build Kurumi Android APK**.
4. Aguarde o job ficar verde (Success).
5. Abra a execução concluída e procure **Artifacts**.
6. Baixe `kurumi-debug-apk` e extraia o APK de dentro do ZIP baixado.
7. Toque em `app-debug.apk` para instalar. O Android pode pedir autorização para instalar apps dessa origem.

## 4. Se não iniciar automaticamente
Na aba Actions, abra o workflow **Build Kurumi Android APK** e toque em **Run workflow**.

## Observações
- O workflow gera um APK `debug`, adequado para testes pessoais, não uma versão de publicação na Play Store.
- O primeiro build pode demorar alguns minutos.
- O GitHub Actions tem limites de uso conforme o tipo de conta e repositório.
- O APK só estará disponível depois que o workflow terminar com sucesso.
- Não compartilhe tokens, senhas ou chaves privadas no código nem em mensagens.
