# Deploy do Zyveron Flix no Easypanel

## 1. Criar o Serviço no Easypanel
1. No projeto da sua VPS no **Easypanel**, clique em **+ Service** → **App**.
2. Nome do serviço: `zyveron-flix`.
3. Em **Source** → **GitHub**:
   - **Repository:** `Carlosaugt7/ZyveronPlay`
   - **Branch:** `main`
   - **Build Path / Root Directory:** `zyveron flix`
   - **Build Method:** **Dockerfile** (arquivo `Dockerfile` dentro de `zyveron flix`).

## 2. Configurar Domínio
1. Em **Domains**, clique em **Add Domain**:
   - **Host:** `flix.loja-am.top`
   - **Port:** `80`
   - **HTTPS:** Se já tiver apontado o DNS A da VPS, pode ativar HTTPS (Let's Encrypt) ou usar `http://flix.loja-am.top` inicialmente — o sistema aceita ambos automaticamente.

## 3. Configurar Volume Persistente (Obrigatório)
Para não perder configurações, marca, logs e sessões ao atualizar o container:
1. Vá em **Mounts / Volumes** → **Add Mount**:
   - **Type:** Volume
   - **Name:** `zyveron_flix_data`
   - **Mount Path:** `/data/zyveron-flix`

## 4. Variáveis de Ambiente (Opcional)
Em **Environment**:
- `ZYVERON_PRIVATE_DIR=/data/zyveron-flix` (já vem padrão no Dockerfile)
- `ZYVERON_ALLOW_HTTP=1` (permite `http://flix.loja-am.top` além de HTTPS)
- `ZYVERON_ADMIN_PASSWORD=SuaSenhaForteAqui` *(opcional: define a senha inicial do `/admin` antes do primeiro acesso)*

## 5. Acessos após o Deploy
- **WebPlayer (TV / Navegador):** `http://flix.loja-am.top`
  - Exibe automaticamente **MAC** e **Chave (Key)** para ativação no **Painel Gestor Zyveron**.
- **Painel Admin local (marca, YouTube/Spotify, diagnósticos):** `http://flix.loja-am.top/admin`
  - **Usuário:** `admin`
  - **Senha inicial padrão:** `ZyvFlix@2026#Admin94` *(altere em "Minha conta" ou via `ZYVERON_ADMIN_PASSWORD`)*
- **Portal Media Station X (MSX):** `flix.loja-am.top/msx/start.json`
