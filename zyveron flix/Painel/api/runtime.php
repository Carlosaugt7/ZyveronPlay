<?php
declare(strict_types=1);

namespace MaxTv;

if (getenv('WEBPLAYER_LOCAL_PROXY')==='1' && ($_SERVER['REMOTE_ADDR'] ?? '')==='127.0.0.1') {
    $_SERVER['HTTPS']='on';
    $_SERVER['SERVER_PORT']='443';
}

final class Failure extends \RuntimeException {}
function reject(int $status, string $message): void { throw new Failure($message, $status); }
function field(array $data, string $key, int $max, string $default = ''): string {
    if (!isset($data[$key])) return $default;
    if (!is_scalar($data[$key]) || strlen((string)$data[$key]) > $max || preg_match('/[\x00-\x1f\x7f]/', (string)$data[$key])) reject(422, 'Campo inválido.');
    return (string)$data[$key];
}
function text($value): string { return is_scalar($value) ? (string)$value : ''; }
function identifier($value): string {
    $id = text($value);
    if (!preg_match('/^\d{1,18}$/D', $id)) reject(422, 'Identificador inválido.');
    return $id;
}
function safeBase(string $value): string {
    $value = rtrim($value, '/');
    $p = parse_url($value);
    if (!$p || ($p['scheme'] ?? '') !== 'https' || empty($p['host']) || isset($p['user']) || isset($p['pass']) || isset($p['query']) || isset($p['fragment']) || preg_match('/[\s\\\\]/', $value)) reject(503, 'A origem precisa de um endereço HTTPS válido.');
    return $value;
}
function mediaImage($value, string $base = ''): string {
    if (is_array($value)) $value = reset($value);
    $url = text($value);
    if ($base && substr($url,0,1) === '/' && substr($url,0,2) !== '//') $url = $base.$url;
    if (substr($url,0,7) === 'http://') $url = 'https://'.substr($url,7);
    $p = parse_url($url);
    return $p && ($p['scheme'] ?? '') === 'https' && !empty($p['host']) && !isset($p['user']) && !isset($p['pass']) && !preg_match('/[\s\\\\]/', $url) ? $url : '';
}
function publicAddresses(string $host): array {
    $ips = filter_var($host, FILTER_VALIDATE_IP, FILTER_FLAG_IPV4) ? [$host] : gethostbynamel($host);
    if (!$ips) reject(502, 'O servidor de conteúdo não respondeu ao DNS.');
    foreach ($ips as $ip) {
        if (!filter_var($ip, FILTER_VALIDATE_IP, FILTER_FLAG_IPV4 | FILTER_FLAG_NO_PRIV_RANGE | FILTER_FLAG_NO_RES_RANGE) || preg_match('/^(100\.(6[4-9]|[7-9]\d|1[01]\d|12[0-7])\.|192\.0\.0\.|198\.(18|19)\.|22[4-9]\.|23\d\.)/', $ip)) reject(502, 'A origem configurada não é pública.');
    }
    return array_values(array_unique($ips));
}
function publicV4(string $host): string {
    // A second attempt must be able to reach the other public address of the same host.
    static $next=[];
    $ips=publicAddresses($host);
    $i=$next[$host]??0;$next[$host]=$i+1;
    return $ips[$i%count($ips)];
}
// The operator must opt in for this exact provider. Never retry an authorization
// denial, a TLS validation error, a redirect target or a partially delivered list.
function optionalHttp(string $url,array $allowed,int $status,int $errno): string {
    if (strpos($url,'https://')!==0 || !in_array($errno,[0,7,28],true)
        || !in_array($status,[0,404,408,500,502,503,504],true)) return '';
    $plain='http:'.substr($url,6);
    foreach ($allowed as $key=>$base) {
        if (strpos((string)$key,'retry:')!==0 || strpos($plain,$base.'/')!==0) continue;
        $path=substr($plain,strlen($base));
        if (preg_match('~^/(?:player_api\.php\?|(?:movie|series|live)/)~',$path)) return $plain;
    }
    return '';
}
// Only accepts paths assembled by the panel adapter. Never follows redirects with credentials.
function httpJson(string $url, ?array $post = null, string $bearer = '', int $max = 262144, array $allowedHttp = [], array $redirects = [], int $hops = 0, ?callable $sink = null, bool $second=false): array {
    $host = (string)parse_url($url, PHP_URL_HOST);
    $https = parse_url($url, PHP_URL_SCHEME) === 'https';
    $port = (int)(parse_url($url, PHP_URL_PORT) ?: ($https ? 443 : 80));
    $endpoint = strtok($url, '?');
    $plainAllowed = !$https && $post === null && $bearer === '' && in_array(substr($endpoint,0,-strlen('/player_api.php')), $allowedHttp,true) && substr($endpoint,-strlen('/player_api.php')) === '/player_api.php';
    if ((!$https && !$plainAllowed) || !preg_match('/^[a-z0-9.-]+$/iD', $host)) reject(502, 'Origem de metadados inválida.');
    $ip = publicV4($host);
    $buffer = ''; $bytes=0; $oversized=false;
    $ch = curl_init($url);
    $headers = ['Accept: application/json'];
    if ($bearer !== '') $headers[] = 'Authorization: Bearer '.$bearer;
    if ($post !== null) {
        $headers[] = 'Content-Type: application/json';
        curl_setopt($ch, CURLOPT_POSTFIELDS, json_encode($post, JSON_THROW_ON_ERROR));
    }
    curl_setopt_array($ch, [
        CURLOPT_HTTPHEADER => $headers, CURLOPT_PROTOCOLS => $https ? CURLPROTO_HTTPS : CURLPROTO_HTTP,
        CURLOPT_SSL_VERIFYPEER => true, CURLOPT_SSL_VERIFYHOST => 2, CURLOPT_FOLLOWLOCATION => false,
        CURLOPT_CONNECTTIMEOUT => 6, CURLOPT_TIMEOUT => $sink!==null ? 55 : ($max > 1000000 ? 25 : 10),
        CURLOPT_RESOLVE => [$host.':'.$port.':'.$ip], CURLOPT_PROXY => '',
        CURLOPT_ENCODING => '', CURLOPT_USERAGENT => 'MAX-WebPlayer-MSX/1.0',
        CURLOPT_WRITEFUNCTION => static function ($handle, string $chunk) use (&$buffer, &$bytes, &$oversized, $sink, $max): int {
            $size=strlen($chunk);
            $status=(int)curl_getinfo($handle,CURLINFO_RESPONSE_CODE);
            if ($status < 200 || $status > 299) return $size;
            $bytes += $size;
            if ($bytes > $max) { $oversized=true; return 0; }
            if ($sink !== null) $sink($chunk);
            else $buffer .= $chunk;
            return $size;
        }
    ]);
    $ok = curl_exec($ch); $status = (int)curl_getinfo($ch, CURLINFO_RESPONSE_CODE);
    $next = (string)curl_getinfo($ch, CURLINFO_REDIRECT_URL);
    $errno=$ok===false ? curl_errno($ch) : 0;
    curl_close($ch);
    if ($https && !$hops && !$bytes && !$oversized && $post===null && $bearer==='') {
        $plain=optionalHttp($url,$allowedHttp,$status,$errno);
        if ($plain!=='') return httpJson($plain,null,'',$max,$allowedHttp,$redirects,0,$sink,true);
    }
    if (!$second && $sink!==null && !$bytes && !$oversized && $post===null
        && in_array($status,[0,408,502,503,504],true) && count(publicAddresses($host))>1) {
        return httpJson($url,$post,$bearer,$max,$allowedHttp,$redirects,$hops,$sink,true);
    }
    if ($oversized) reject(502, 'O catálogo do provedor excedeu o limite de transferência. Abra uma categoria.');
    // A temporary gateway failure can use the same explicitly approved API
    // destination as its normal redirect. Never replay a partially streamed list.
    if ($plainAllowed && $hops === 0 && $bytes === 0 && in_array($status,[0,408,500,502,503,504],true)) {
        $original = substr($endpoint,0,-strlen('/player_api.php'));
        $fallback = $redirects[$original][0] ?? '';
        if (is_string($fallback) && preg_match('~^https?://[a-z0-9.-]+(?::[0-9]+)?$~iD',$fallback)) {
            return httpJson($fallback.'/player_api.php?'.parse_url($url,PHP_URL_QUERY),null,'',$max,[$fallback],[],$hops+1,$sink);
        }
    }
    if ($ok === false) {
        $reason=[6=>'Falha de DNS',7=>'Conexão recusada ou indisponível',18=>'Resposta interrompida',28=>'Tempo de resposta esgotado',35=>'Falha na conexão TLS',60=>'Certificado HTTPS inválido'][$errno]??'Falha na conexão';
        reject(502,$reason.' ao consultar o provedor ('.$errno.').');
    }
    if ($next && in_array($status,[301,302,303,307,308],true) && $plainAllowed && $hops < 2) {
        $original = substr($endpoint,0,-strlen('/player_api.php'));
        $destBase = substr((string)strtok($next,'?'),0,-strlen('/player_api.php'));
        if (in_array($destBase,$redirects[$original] ?? [],true) && strtok($next,'?') === $destBase.'/player_api.php') {
            // Only forward the original allowed Xtream query to the approved API path.
            return httpJson($destBase.'/player_api.php?'.parse_url($url,PHP_URL_QUERY),null,'',$max,[$destBase],[],$hops+1,$sink);
        }
    }
    if (in_array($status,[401,403], true)) reject(403, 'Acesso negado pelo provedor.');
    if ($status === 429) reject(429, 'Aguarde e tente novamente.');
    if ($status < 200 || $status > 299) reject(502, 'O provedor respondeu com HTTP '.$status.'.');
    if ($sink !== null) {
        if ($bytes===0) reject(502,'O provedor entregou uma lista vazia sem JSON.');
        return [];
    }
    $data = json_decode($buffer, true, 64);
    if (!is_array($data)) reject(502, 'Resposta de catálogo ou painel inválida.');
    return $data;
}
function containedPath(string $candidate, string $root): bool {
    $candidate = str_replace('\\','/', $candidate); $root = rtrim(str_replace('\\','/',$root),'/');
    if (DIRECTORY_SEPARATOR === '\\') { $candidate = strtolower($candidate); $root = strtolower($root); }
    return $candidate === $root || strpos($candidate, $root.'/') === 0;
}
function storage(array $cfg): \PDO {
    $web = realpath($_SERVER['DOCUMENT_ROOT'] ?? '') ?: dirname(__DIR__);
    $home = getenv('HOME') ?: dirname($web);
    $path = $cfg['private_dir'] ?: rtrim($home, '/\\').'/.webplayer-msx/'.substr(hash('sha256', __DIR__),0,20);
    if (containedPath($path, $web)) reject(503, 'Configure private_dir fora da área publicada.');
    if (!is_dir($path) && !@mkdir($path, 0700, true) && !is_dir($path)) reject(503, 'Não foi possível abrir a área privada.');
    $real = realpath($path);
    if (!$real || containedPath($real, $web) || !is_writable($real)) reject(503, 'Área privada indisponível.');
    umask(0077);
    $sessionPath = $real.'/sessions';
    if (!is_dir($sessionPath) && !@mkdir($sessionPath,0700) && !is_dir($sessionPath)) reject(503, 'Armazenamento de sessão indisponível.');
    session_save_path($sessionPath);
    $db = new \PDO('sqlite:'.$real.'/state.sqlite', null, null, [\PDO::ATTR_ERRMODE=>\PDO::ERRMODE_EXCEPTION]);
    $db->exec('PRAGMA busy_timeout=5000');
    $db->exec('CREATE TABLE IF NOT EXISTS rates (id TEXT PRIMARY KEY, hits INTEGER NOT NULL, until_ts INTEGER NOT NULL)');
    $db->exec('CREATE TABLE IF NOT EXISTS cache (id TEXT PRIMARY KEY, value BLOB NOT NULL, until_ts INTEGER NOT NULL)');
    if (random_int(0,63) === 0) { $now = time(); $db->exec("DELETE FROM rates WHERE until_ts < $now"); $db->exec("DELETE FROM cache WHERE until_ts < $now"); }
    return $db;
}
function rate(\PDO $db, string $bucket, int $max, int $seconds): void {
    $now = time(); $key = hash('sha256', $bucket);
    $db->exec('BEGIN IMMEDIATE');
    try {
        $s = $db->prepare('SELECT hits,until_ts FROM rates WHERE id=?'); $s->execute([$key]); $r = $s->fetch(\PDO::FETCH_ASSOC);
        if ($r && $r['until_ts'] > $now && $r['hits'] >= $max) {header('Retry-After: '.max(1,$r['until_ts']-$now)); reject(429,'Muitas tentativas. Aguarde alguns minutos.');}
        $valid = $r && $r['until_ts'] > $now;
        $q = $db->prepare('INSERT OR REPLACE INTO rates(id,hits,until_ts) VALUES(?,?,?)');
        $q->execute([$key,$valid ? $r['hits']+1 : 1,$valid ? $r['until_ts'] : $now+$seconds]);
        $db->exec('COMMIT');
    } catch (\Throwable $e) { $db->exec('ROLLBACK'); throw $e; }
}
function cached(\PDO $db, string $id, int $ttl, callable $load) {
    $id = hash('sha256',$id);
    $s=$db->prepare('SELECT value FROM cache WHERE id=? AND until_ts>?'); $s->execute([$id,time()]);
    $value=$s->fetchColumn(); $s->closeCursor();
    if ($value !== false) return json_decode(gzdecode($value),true,64,JSON_THROW_ON_ERROR);
    $data=$load();
    $value=gzencode(json_encode($data,JSON_INVALID_UTF8_SUBSTITUTE | JSON_THROW_ON_ERROR),3);
    if ($value !== false && strlen($value) <= 4194304) {
        $s=$db->prepare('INSERT OR REPLACE INTO cache(id,value,until_ts) VALUES(?,?,?)');
        $s->bindValue(1,$id); $s->bindValue(2,$value,\PDO::PARAM_LOB); $s->bindValue(3,time()+$ttl,\PDO::PARAM_INT); $s->execute();
    }
    return $data;
}
