# Kurumi Android — MVP 0.4.0

Aplicativo Android nativo em Kotlin + Jetpack Compose.

## Requisitos
- Android Studio Ladybug ou mais recente
- JDK 17
- Android SDK 35
- Dispositivo Android 8.0 (API 26) ou superior

## Como abrir
1. Extraia o ZIP.
2. No Android Studio, selecione **Open** e escolha a pasta `KurumiAndroid`.
3. Aguarde o Gradle sincronizar.
4. Conecte um celular com depuração USB ou inicie um emulador.
5. Execute a configuração `app`.

## O que está implementado
- Interface da Kurumi em Jetpack Compose.
- Reconhecimento de voz em português (pt-BR) pelo serviço de voz disponível no Android.
- Botão para falar (push-to-talk).
- Serviço em primeiro plano para a palavra de ativação “Kurumi”.
- Notificação persistente com ação para desligar a escuta.
- Resposta falada com Android TextToSpeech quando a Activity está ativa.
- `CommandEngine`: camada única de interpretação e execução de comandos, compartilhada pela Activity e pelo serviço de voz.
- Normalização de acentos e variações simples de frases em português.
- Abrir YouTube, WhatsApp, Instagram, Chrome e aplicativos encontrados pelo nome do ícone.
- Abrir as configurações do Android.
- Aumentar, diminuir, silenciar e reativar o volume de mídia.
- Preparar um alarme no aplicativo de relógio, com confirmação visual do Android.
- Pesquisar contatos localmente após autorização explícita de `READ_CONTACTS`.
- Informar o número de um contato encontrado.
- Quando há nomes iguais ou mais de um telefone, mostrar opções (nome, tipo e final do número) em vez de escolher sozinha.
- Pedir confirmação e só então abrir o discador com o número preenchido (`ACTION_DIAL`). A Kurumi não inicia chamadas automaticamente.

## Arquitetura atual
```text
MainActivity (interface + voz manual)
        |
        v
CommandEngine <----- WakeWordService (voz em segundo plano)
        |
        +-- parser de comandos
        +-- executor de ações
        +-- abertura de aplicativos
        +-- volume
        +-- configurações
        +-- alarmes
        +-- PhoneController (consulta local de contatos)
```

## Limitações conhecidas
- A escuta em segundo plano usa `SpeechRecognizer` reiniciado em ciclos. Não é um detector de palavra-chave dedicado e pode depender de rede, do serviço de reconhecimento instalado e das políticas do fabricante. Não há garantia de escuta contínua em todos os aparelhos.
- O Android 14+ exige tipo de serviço `microphone` e permissões específicas. O sistema pode impedir a inicialização se o serviço não for iniciado enquanto a Activity está visível ou se as permissões estiverem ausentes.
- A abertura de aplicativos e telas é limitada quando a Kurumi está em segundo plano. Nessa situação, o serviço reconhece o comando e informa que a ação precisa ser concluída com o app em primeiro plano.
- O acesso a aplicativos instalados depende das regras de visibilidade de pacotes do Android e do fabricante.
- A pesquisa de contatos e a abertura do discador exigem o app em primeiro plano. A Kurumi confirma o contato antes de abrir o discador e nunca disca sozinha.
- Em caso de nomes repetidos, a Kurumi lista opções numeradas (tipo de telefone e final do número). Dá para responder "opção 2" ou "celular". Ela não escolhe um contato arbitrariamente.
- Envio de mensagens, leitura de notificações, controles de Wi-Fi/Bluetooth e integração com IA ainda não estão implementados.
- Ainda não foi gerado APK nem executada compilação neste ambiente; validar a compilação e os testes em Android Studio/dispositivo.

## Câmera e visão computacional — planejado, não implementado
A ideia é tecnicamente possível e ficará para uma etapa posterior. A abordagem recomendada será:
1. O usuário inicia explicitamente uma sessão “Kurumi, use a câmera”.
2. A tela mostra a prévia da câmera e um indicador visível de captura.
3. CameraX captura imagens ou quadros selecionados, com permissão `CAMERA`.
4. Um módulo de visão analisa o conteúdo localmente ou envia imagens para um modelo multimodal, somente com autorização.
5. A Kurumi descreve o que vê e ajuda com a tarefa solicitada.

A câmera não será ativada escondida nem ficará transmitindo continuamente. A sessão terá controles claros para pausar e encerrar. Para uso com a tela apagada, será necessário avaliar as restrições específicas do Android e a necessidade real; o padrão será câmera ativa somente durante uma sessão visível e iniciada pelo usuário.

## Próximas etapas recomendadas
1. Testar contatos com nomes únicos, repetidos e números com formatos diferentes em um aparelho real.
2. Criar testes unitários para o parser do `CommandEngine`.
3. Implementar ações de mensagens com confirmação antes do envio.
4. Adicionar integração de IA com ferramentas permitidas e confirmação para ações sensíveis.
5. Substituir o reconhecimento cíclico por detector de palavra-chave dedicado, após decidir entre operação offline, bateria e licença.
6. Implementar câmera com CameraX e módulo de visão em etapa separada.
