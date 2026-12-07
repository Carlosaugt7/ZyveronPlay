<?php
declare(strict_types=1);
namespace MaxTv;
require_once __DIR__.'/runtime.php';
require_once __DIR__.'/catalog.php';
require_once __DIR__.'/portal.php';
require_once __DIR__.'/zyveron.php';
if (is_file(__DIR__.'/relay-lib.php')) require_once __DIR__.'/relay-lib.php';
ini_set('display_errors','0');
header('Content-Type: application/json; charset=UTF-8');
header('Cache-Control: private, no-store, max-age=0');
header('Referrer-Policy: no-referrer');
header('X-Content-Type-Options: nosniff');
try {
    if (($_SERVER['REQUEST_METHOD'] ?? '') !== 'POST') {header('Allow: POST'); reject(405,'Utilize POST.');}
    $local = PHP_SAPI === 'cli-server' && in_array($_SERVER['REMOTE_ADDR'] ?? '',['127.0.0.1','::1'],true);
    $tls = (isset($_SERVER['HTTPS']) && $_SERVER['HTTPS'] !== 'off')
        || (int)($_SERVER['SERVER_PORT'] ?? 0) === 443
        || strtolower((string)($_SERVER['HTTP_X_FORWARDED_PROTO'] ?? '')) === 'https';
    $cfg=require __DIR__.'/settings.php';
    if (!$tls && !$local && empty($cfg['allow_http'])) reject(403,'Abra o Zyveron Flix por HTTPS.');
    if (strtolower(trim(explode(';',$_SERVER['CONTENT_TYPE'] ?? '')[0])) !== 'application/json') reject(415,'Envie JSON.');
    $origin = $_SERVER['HTTP_ORIGIN'] ?? '';
    $hostHeader = $_SERVER['HTTP_HOST'] ?? '';
    $allowedOrigins = ['https://'.$hostHeader];
    if (!empty($cfg['allow_http']) || $local) $allowedOrigins[] = 'http://'.$hostHeader;
    if ($origin !== '' && !in_array($origin, $allowedOrigins, true)) reject(403,'Origem não autorizada.');
    $body=file_get_contents('php://input',false,null,0,8193);
    if ($body === false || strlen($body)>8192) reject(413,'Solicitação muito grande.');
    $in=json_decode($body,true,12);
    if (!is_array($in)) reject(400,'JSON inválido.');
    $action=field($in,'action',24);
    $db=storage($cfg);
    require_once __DIR__.'/tenant.php';
    $cfg=installationSettings($cfg,$db);
    $forwardedIp = trim(explode(',', (string)($_SERVER['HTTP_CF_CONNECTING_IP'] ?? $_SERVER['HTTP_X_FORWARDED_FOR'] ?? ''))[0]);
    $ip = filter_var($forwardedIp, FILTER_VALIDATE_IP) ? $forwardedIp : ($_SERVER['REMOTE_ADDR'] ?? '');
    if ($action!=='sync') rate($db,'api:'.$ip,300,60);
    $path=rtrim(str_replace('\\','/',dirname(dirname($_SERVER['SCRIPT_NAME']))),'/').'/';
    $suffix=substr(hash('sha256',__DIR__),0,12);
    $deviceCookie='maxd_'.$suffix;
    $params=['path'=>$path,'secure'=>$tls,'httponly'=>true,'samesite'=>$tls?'None':'Lax'];
    $seed=$_COOKIE[$deviceCookie] ?? '';
    if (!is_string($seed) || !preg_match('/^[0-9a-f]{64}$/D',$seed)) {
        $seed=bin2hex(random_bytes(32));
        setcookie($deviceCookie,$seed,['expires'=>time()+31536000]+$params);
    }
    session_name('maxs_'.$suffix);
    ini_set('session.use_strict_mode','1'); ini_set('session.use_only_cookies','1'); ini_set('session.gc_maxlifetime','2592000');
    session_set_cookie_params(['lifetime'=>0]+$params);
    if (!session_start()) reject(503,'Sessão indisponível.');
    if (!isset($_SESSION['csrf'])) $_SESSION['csrf']=bin2hex(random_bytes(24));
    $deviceId='msx-'.substr(hash('sha256','device|'.$seed),0,48);
    if (isset($_SESSION['deviceId']) && $_SESSION['deviceId'] !== $deviceId) {
        $_SESSION=[]; session_regenerate_id(true); $_SESSION['csrf']=bin2hex(random_bytes(24));
    }
    $_SESSION['deviceId']=$deviceId;
    $db->exec('CREATE TABLE IF NOT EXISTS devices (id TEXT PRIMARY KEY, token TEXT NOT NULL)');
    $tokenQuery=$db->prepare('SELECT token FROM devices WHERE id=?');
    $tokenQuery->execute([$deviceId]); $token=$tokenQuery->fetchColumn(); $tokenQuery->closeCursor();
    $_SESSION['deviceToken']=$token !== false ? $token : hash('sha256','binding|'.$seed);
    if ($action !== 'boot' && !hash_equals($_SESSION['csrf'], $_SERVER['HTTP_X_CSRF_TOKEN'] ?? '')) {
        $csrfMismatch=true;
        reject(403,'Sessão de segurança expirada. Reabra o aplicativo.');
    }
    $managed=!empty($cfg['local_panel']) && $cfg['mode']==='desktop';
    if ($managed) {
        require_once __DIR__.'/clients.php';
        clientTable($db);
        if ($action==='sync') rate($db,'sync:'.$deviceId,45,60);
        clientSync($db);
        $version=(string)($_SESSION['revision']??0);
        if (!in_array($action,['boot','login','logout','zyveron_activate'],true) && isset($_SERVER['HTTP_X_MX_REVISION']) && $_SERVER['HTTP_X_MX_REVISION']!==$version) {
            http_response_code(409);echo json_encode(['ok'=>false,'reason'=>'reload']);exit;
        }
        if ($action==='sync') {
            echo json_encode(['ok'=>true,'data'=>['authenticated'=>isset($_SESSION['account']),'revision'=>$version]]);exit;
        }
        if (in_array($action,['login','logout','zyveron_activate'],true)) clientForget($db);
    }
    if ($action==='login' || $action==='zyveron_activate') {
        rate($db,'login:'.$ip,30,300);
        if ($action==='login') rate($db,'login-account:'.field($in,'username',128),30,300);
    }
    if (in_array($action,['login','logout','zyveron_activate'],true) && isset($_SESSION['account']) && function_exists(__NAMESPACE__.'\\relayRevoke')) relayRevoke($db);
    $transport=static function(string $url, ?array $post=null, string $bearer='', int $max=262144, ?callable $sink=null) use($cfg): array {
        return httpJson($url,$post,$bearer,$max,$cfg['http_metadata_origins'] ?? [],$cfg['metadata_redirects'] ?? [],0,$sink);
    };
    $portal=new Portal($cfg,$db,$transport);
    if ($action==='sync_catalog') {
        $a=$_SESSION['account']??[];
        if (($a['deadline']??0)<=time() || (!empty($a['expiry']) && $a['expiry']<=time())) reject(401,'Sessão expirada.');
        if (!empty($_SESSION['zyveron_mac']) && !empty($_SESSION['zyveron_key'])) {
            $resolved = zyveronResolveDevice($db, (string)$_SESSION['zyveron_mac'], (string)$_SESSION['zyveron_key'], false, 0);
            $cfg = installationSettings($cfg, $db);
            $portal = new Portal($cfg, $db, $transport);
            $portal->dispatch([
                'action' => 'login',
                'username' => $resolved['username'],
                'password' => $resolved['password'],
                'serverId' => $resolved['serverId'],
                'remember' => true,
            ]);
        }
        if ($db->query("SELECT 1 FROM sqlite_master WHERE type='table' AND name='catalog_scopes'")->fetchColumn()) {
            $db->exec('UPDATE catalog_scopes SET expires = 0');
        }
        if ($db->query("SELECT 1 FROM sqlite_master WHERE type='table' AND name='cache'")->fetchColumn()) {
            $db->exec("DELETE FROM cache WHERE id LIKE '%:categories:%' OR id LIKE '%:catalog:%' OR id LIKE '%:list:%'");
        }
        session_write_close();
        echo json_encode(['ok'=>true,'data'=>['synced'=>true]],JSON_UNESCAPED_SLASHES|JSON_THROW_ON_ERROR);
        exit;
    }
    if ($action==='diagnostic') {
        $a=$_SESSION['account']??[];
        if (($a['deadline']??0)<=time() || (!empty($a['expiry']) && $a['expiry']<=time())) reject(401,'Sessão expirada.');
        require_once __DIR__.'/diagnostics.php';
        diagClient($in);
        echo '{"ok":true,"data":{}}';exit;
    }
    if ($action === 'zyveron_activate') {
        $mac = field($in, 'mac', 24);
        $dKey = field($in, 'deviceKey', 32);
        $restore = !empty($in['restore']);
        $plIdx = (int)($in['playlistIndex'] ?? 0);
        $resolved = zyveronResolveDevice($db, $mac, $dKey, $restore, $plIdx);
        $cfg = installationSettings($cfg, $db);
        $portal = new Portal($cfg, $db, $transport);
        $data = $portal->dispatch([
            'action' => 'login',
            'username' => $resolved['username'],
            'password' => $resolved['password'],
            'serverId' => $resolved['serverId'],
            'remember' => true,
        ]);
        $_SESSION['zyveron_mac'] = $resolved['mac'];
        $_SESSION['zyveron_key'] = $resolved['deviceKey'];
        $data['zyveron'] = [
            'mac' => $resolved['mac'],
            'deviceKey' => $resolved['deviceKey'],
            'expirationDate' => $resolved['expirationDate'],
            'hasPlaylist2' => $resolved['hasPlaylist2'],
        ];
    } else {
        $data=$portal->dispatch($in);
        if ($action==='playback') {
            try {require_once __DIR__.'/diagnostics.php';$data['report']=diagBegin($in,$data);}
            catch (\Throwable $ignored) { /* Playback remains available during diagnostics outages. */ }
        }
    }
    if ($action==='login' || $action==='logout' || $action==='zyveron_activate') {
        if (($action==='login' || $action==='zyveron_activate') && $cfg['mode']==='myplayer') {
            $save=$db->prepare('INSERT OR REPLACE INTO devices(id,token) VALUES(?,?)'); $save->execute([$deviceId,$_SESSION['deviceToken']]);
        }
        session_regenerate_id(true);
        $expiry=($action==='login' || $action==='zyveron_activate') && (!empty($in['remember']) || $action==='zyveron_activate') ? (int)$_SESSION['account']['deadline'] : 0;
        setcookie(session_name(),session_id(),['expires'=>$expiry]+$params);
    }
    if ($managed) {
        if (!empty($_SESSION['account']) && empty($_SESSION['client'])) clientRegister($db);
        if (is_array($data) && isset($data['authenticated'])) $data['revision']=(string)($_SESSION['revision']??0);
        if ($action==='logout' && !empty($in['clearDevice'])) {
            $db->prepare('DELETE FROM devices WHERE id=?')->execute([$deviceId]);
            if ($db->query("SELECT 1 FROM sqlite_master WHERE type='table' AND name='pairing'")->fetchColumn())
                $db->prepare('DELETE FROM pairing WHERE device=?')->execute([$deviceId]);
            setcookie($deviceCookie,'',['expires'=>1]+$params);
            setcookie(session_name(),'',['expires'=>1]+$params);
            $_SESSION=[];
        }
    }
    session_write_close();
    echo json_encode(['ok'=>true,'data'=>$data],JSON_UNESCAPED_SLASHES|JSON_INVALID_UTF8_SUBSTITUTE|JSON_THROW_ON_ERROR);
} catch (\Throwable $e) {
    $known=$e instanceof Failure;
    if (!empty($managed) && isset($_SESSION['client']) && empty($_SESSION['account']) && session_status()===PHP_SESSION_ACTIVE) clientForget($db);
    if ($known && in_array($e->getCode(),[401,403],true) && !isset($_SESSION['account']) && isset($db) && session_status() === PHP_SESSION_ACTIVE && function_exists(__NAMESPACE__.'\\relayRevoke')) relayRevoke($db);
    http_response_code($known ? $e->getCode() : 503);
    $reason=$known ? 'request' : ($e instanceof \PDOException ? 'storage_'.(int)($e->errorInfo[1] ?? 0) : 'internal');
    if ($reason==='storage_5') {
        header('Retry-After: 1');
        echo json_encode(['ok'=>false,'error'=>'Servidor ocupado por outra atualização. Tente novamente em instantes.','reason'=>$reason],JSON_UNESCAPED_UNICODE);
        exit;
    }
    echo json_encode(['ok'=>false,'error'=>$known ? $e->getMessage() : 'API indisponível. Verifique PHP, extensões e armazenamento privado.','reason'=>!empty($csrfMismatch) ? 'csrf' : $reason],JSON_UNESCAPED_UNICODE);
}
