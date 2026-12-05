<?php
declare(strict_types=1);
namespace MaxTv;

function rotatingMediaHost(string $from, string $next, array $accounts): string {
    if (!isset($accounts[$from])) return '';
    $parts=parse_url($next);
    if (!$parts || isset($parts['user']) || isset($parts['pass']) || isset($parts['fragment'])) return '';
    $ports=['http'=>80,'https'=>443];
    $scheme=$parts['scheme'] ?? '';
    if (!isset($ports[$scheme]) || ($parts['port'] ?? $ports[$scheme])!==$ports[$scheme]) return '';
    $host=strtolower($parts['host'] ?? '');
    $account=strtolower($accounts[$from]);
    if ($account==='' || !preg_match('/^[a-z0-9-]+\.workers\.dev$/D',$account)) return '';
    $labels=explode('.',$host,2);
    if (count($labels)!==2 || $labels[1]!==$account || !preg_match('/^[a-z0-9][a-z0-9-]{0,61}[a-z0-9]$/D',$labels[0])) return '';
    return $host;
}

// Tokens guardados por hash. A chave de decifragem só existe no bilhete do player.
function relayOrigin(string $url, array $cfg): array {
    $parts = parse_url($url);
    if (!$parts || !in_array($parts['scheme'] ?? '', ['http','https'], true)
        || !in_array(strtolower($parts['host'] ?? ''), $cfg['relay_hosts'] ?? [], true)
        || isset($parts['user']) || isset($parts['pass']) || isset($parts['fragment'])
        || preg_match('/[\x00-\x20\x7f\\\\]/', $url)) reject(502, 'Origem de vídeo não autorizada.');
    $port = $parts['port'] ?? ($parts['scheme'] === 'https' ? 443 : 80);
    if (!in_array($port, $cfg['relay_ports'] ?? [80,443], true)) reject(502, 'Porta de vídeo não autorizada.');
    return [$parts['host'], $port];
}
function relayTable(\PDO $db): void {
    $db->exec('CREATE TABLE IF NOT EXISTS media_tickets (id TEXT PRIMARY KEY, owner TEXT NOT NULL, data TEXT NOT NULL, expires INTEGER NOT NULL)');
    $db->exec('CREATE INDEX IF NOT EXISTS media_owner ON media_tickets(owner)');
}

// Credenciais de login só seguem para as origens de autenticação aprovadas.
// CDNs recebem exclusivamente o link de entrega emitido pelo provedor.
function relayRedirect(string $next, string $initial, array $cfg): void {
    list($host) = relayOrigin($next,$cfg);
    $loginHosts = [(string)parse_url($initial, PHP_URL_HOST)];
    $origin = parse_url($initial, PHP_URL_SCHEME).'://'.parse_url($initial, PHP_URL_HOST);
    if (parse_url($initial,PHP_URL_PORT)) $origin .= ':'.parse_url($initial,PHP_URL_PORT);
    foreach ($cfg['metadata_redirects'][$origin] ?? [] as $base) $loginHosts[] = parse_url($base,PHP_URL_HOST);
    if (in_array($host,$loginHosts,true)) return;
    $parts = explode('/', trim((string)parse_url($initial, PHP_URL_PATH),'/'));
    $folders = ['live','movie','series'];
    $values = rawurldecode(rawurldecode($next));
    for ($i=0; $i+3<count($parts); $i++) {
        if (!in_array($parts[$i],$folders,true)) continue;
        foreach ([$parts[$i+1],$parts[$i+2]] as $part) {
            $part=rawurldecode($part);
            if ($part !== '' && strpos($values,$part)!==false) reject(502,'A CDN precisa receber um link de mídia sem credenciais de login.');
        }
        return;
    }
    reject(502,'Caminho de vídeo desconhecido.');
}
// Only the registered provider can issue the first redirect for this ticket.
// A signed media path never grants permission to forward account credentials.
function signedDelivery(string $initial,string $next,array $cfg): bool {
    $origin=strtolower((string)parse_url($initial,PHP_URL_HOST));
    if (empty($cfg['signed_delivery'][$origin])) return false;
    $p=parse_url($next);
    $host=strtolower($p['host']??'');
    $scheme=$p['scheme']??'';
    if (!in_array($scheme,['https','http'],true) || $host===$origin || isset($p['user']) || isset($p['pass']) || isset($p['fragment'])) return false;
    $port=$scheme==='https'?443:80;
    if (($p['port']??$port)!==$port || !preg_match('/^[a-z0-9.-]+$/D',$host)) return false;
    $opaque=preg_match('~^/[a-zA-Z0-9_-]{1,32}/[^/]{64,}$~D',$p['path']??'');
    parse_str($p['query']??'', $query);
    $ticket=isset($query['token']) && is_string($query['token']) && $query['token']!==''
        && preg_match('~^/[a-zA-Z0-9_-]+/[^/]+/[^/]+$~D',$p['path']??'');
    if (!$opaque && !$ticket) return false;
    $local=$cfg;$local['relay_hosts'][]=$host;
    relayRedirect($next,$initial,$local);
    return true;
}
// The write callback deliberately stops on HTTP errors before forwarding any body.
function relayRetryErrno(int $status,int $errno): int {
    return $errno===23 && $status>=400 ? 0 : $errno;
}
function movieRequestRange(string $range,bool $continuous,bool $signed): string {
    // A full movie exceeds shared hosting response limits. Keep probes small and
    // allow larger reads of the MP4 index on the alternate route.
    return vodRange($range!==''?$range:'bytes=0-', $continuous?8388608:($signed?2097152:524288));
}
// Short-lived numeric result, scoped to one valid playback ticket. Never log media URLs.
function mediaResult(\PDO $db,string $ticket,?string $result=null): string {
    $id=hash('sha256','media-result|'.$ticket);
    if ($result!==null) {
        $db->prepare('INSERT OR REPLACE INTO cache(id,value,until_ts) VALUES(?,?,?)')->execute([$id,$result,time()+240]);
        return $result;
    }
    $q=$db->prepare('SELECT value FROM cache WHERE id=? AND until_ts>?');
    $q->execute([$id,time()]);
    return (string)$q->fetchColumn();
}
function vodRange(string $range,int $size=524288): string {
    if (!preg_match('/^bytes=(\d{1,18})-(\d{0,18})$/D', $range, $m)) return $range;
    $start=(int)$m[1];
    $limit=$start + $size - 1;
    $end=$m[2] === '' ? $limit : min($limit,(int)$m[2]);
    if ($end < $start) reject(416,'Faixa inválida.');
    return 'bytes='.$start.'-'.$end;
}
function directCdnTls(string $url, array $cfg): string {
    $parts=parse_url($url);
    if (!$parts || ($parts['scheme'] ?? '') !== 'http' || ($parts['port'] ?? 80) !== 80 || !in_array($parts['host'] ?? '', $cfg['direct_cdn_hosts'] ?? [],true)) return $url;
    return 'https://'.$parts['host'].($parts['path'] ?? '/').(isset($parts['query']) ? '?'.$parts['query'] : '');
}
function approvedMediaFallback(string $url, array $cfg): string {
    $p=parse_url($url);
    if (!$p || !preg_match('~^/(live|movie|series)/~',$p['path'] ?? '')) return '';
    $base=$p['scheme'].'://'.$p['host'].(isset($p['port']) ? ':'.$p['port'] : '');
    $fallback=$cfg['metadata_redirects'][$base][0] ?? '';
    if (!is_string($fallback) || !preg_match('~^https?://[a-z0-9.-]+(?::[0-9]+)?$~iD',$fallback)) return '';
    $next=$fallback.$p['path'].(isset($p['query']) ? '?'.$p['query'] : '');
    relayRedirect($next,$url,$cfg);
    return $next;
}
function relayUrl(\PDO $db, array $cfg, string $upstreamUrl): string {
    relayOrigin($upstreamUrl, $cfg);
    if (session_status() !== PHP_SESSION_ACTIVE || empty($_SESSION['account'])) reject(401, 'Sessão encerrada.');
    $account = $_SESSION['account'];
    $expires = min(time()+4*3600, (int)$account['deadline'], (int)($account['expiry'] ?: PHP_INT_MAX));
    if ($expires <= time()) reject(401, 'Acesso vencido.');
    relayTable($db);
    $db->prepare('DELETE FROM media_tickets WHERE expires <= ?')->execute([time()]);
    $owner = hash('sha256', session_id());
    $secret = random_bytes(32);
    $nonce = random_bytes(12);
    $encrypted = openssl_encrypt($upstreamUrl, 'aes-256-gcm', $secret, OPENSSL_RAW_DATA, $nonce, $tag);
    if ($encrypted === false) reject(503, 'Falha ao emitir acesso ao vídeo.');
    $host = $_SERVER['HTTP_HOST'] ?? '';
    if (!preg_match('/^[a-z0-9.-]+(?::[0-9]{1,5})?$/iD', $host)) reject(400, 'Domínio inválido.');
    $values=[hash('sha256',$secret),$owner,base64_encode($nonce.$tag.$encrypted),$expires];
    if (isset($_SESSION['client'],$_SESSION['revision'])) {
        // A request already in progress cannot issue a ticket after a remote change.
        $insert=$db->prepare('INSERT INTO media_tickets SELECT ?,?,?,? FROM clients WHERE id=? AND owner=? AND revision=? AND deadline>?');
        $insert->execute(array_merge($values,[$_SESSION['client'],$owner,$_SESSION['revision'],time()]));
        if (!$insert->rowCount()) reject(409,'Acesso atualizado. Reabra o catálogo.');
    } else $db->prepare('INSERT INTO media_tickets VALUES (?,?,?,?)')->execute($values);
    $https = (!empty($_SERVER['HTTPS']) && $_SERVER['HTTPS'] !== 'off')
        || (int)($_SERVER['SERVER_PORT'] ?? 0) === 443
        || strtolower((string)($_SERVER['HTTP_X_FORWARDED_PROTO'] ?? '')) === 'https';
    $scheme = $https ? 'https' : 'http';
    return $scheme.'://'.$host.rtrim(dirname($_SERVER['SCRIPT_NAME']), '/').'/relay.php?t='.bin2hex($secret);
}
// Reuse an already working delivery address for adjacent byte ranges. The
// original ticket must still be valid, and revocation clears both entries.
function deliveryCache(\PDO $db,string $ticket,?string $url=null): string {
    $key=hex2bin($ticket);
    $id=hash('sha256',"delivery\0".$key);
    if ($url==='') {
        $db->prepare('DELETE FROM media_tickets WHERE id=?')->execute([$id]);return '';
    }
    if ($url!==null) {
        $iv=random_bytes(12);
        $data=openssl_encrypt($url,'aes-256-gcm',$key,OPENSSL_RAW_DATA,$iv,$tag,'delivery');
        if ($data!==false) $db->prepare('INSERT OR REPLACE INTO media_tickets(id,owner,data,expires) SELECT ?,owner,?,min(expires,CAST(? AS INTEGER)) FROM media_tickets WHERE id=?')
            ->execute([$id,base64_encode($iv.$tag.$data),time()+120,hash('sha256',$key)]);
        return '';
    }
    $s=$db->prepare('SELECT data FROM media_tickets WHERE id=? AND expires>?');
    $s->execute([$id,time()]);$raw=base64_decode((string)$s->fetchColumn(),true);
    if (!$raw || strlen($raw)<29) return '';
    return (string)openssl_decrypt(substr($raw,28),'aes-256-gcm',$key,OPENSSL_RAW_DATA,substr($raw,0,12),substr($raw,12,16),'delivery');
}
function relayRevoke(\PDO $db): void {
    relayTable($db);
    $db->prepare('DELETE FROM media_tickets WHERE owner=?')->execute([hash('sha256',session_id())]);
}
function relayRead(\PDO $db, string $token): string {
    if (!preg_match('/^[0-9a-f]{64}$/D', $token)) reject(404, 'Vídeo indisponível.');
    $secret = hex2bin($token);
    relayTable($db);
    $s = $db->prepare('SELECT data FROM media_tickets WHERE id=? AND expires>?');
    $s->execute([hash('sha256',$secret),time()]);
    $value = $s->fetchColumn();
    if (!$value) reject(410, 'Acesso expirado. Abra o vídeo novamente.');
    $raw = base64_decode($value, true);
    $url = openssl_decrypt(substr($raw,28), 'aes-256-gcm', $secret, OPENSSL_RAW_DATA, substr($raw,0,12), substr($raw,12,16));
    if ($url === false) reject(410, 'Acesso expirado.');
    return $url;
}

// Per-stream key stays on the server. Child references expire and are revoked
// with the parent ticket. Stable URLs allow a TV to recognize overlapping segments.
function playlistKey(\PDO $db,string $ticket): string {
    $parent=hash('sha256',hex2bin($ticket));
    $id=hash('sha256',"hls\0".$ticket);
    $get=$db->prepare('SELECT data FROM media_tickets WHERE id=? AND expires>?');
    $get->execute([$id,time()]);$key=$get->fetchColumn();$get->closeCursor();
    if (!$key) {
        $db->prepare('INSERT OR IGNORE INTO media_tickets(id,owner,data,expires) SELECT ?,owner,?,expires FROM media_tickets WHERE id=? AND expires>?')
           ->execute([$id,bin2hex(random_bytes(32)),$parent,time()]);
        $get->execute([$id,time()]);$key=$get->fetchColumn();
    }
    if (!$key) reject(410,'Lista expirada.');
    return hex2bin($key);
}
function playlistChild(string $key,string $value): array {
    if (strlen($value)>24000) reject(400,'Referência longa demais.');
    $raw=base64_decode(strtr($value,'-_','+/'),true);
    if (!$raw || strlen($raw)<29) reject(400,'Segmento inválido.');
    $plain=openssl_decrypt(substr($raw,28),'aes-256-gcm',$key,OPENSSL_RAW_DATA,substr($raw,0,12),substr($raw,12,16),'mx-hls');
    $data=json_decode((string)$plain,true);
    if (!is_array($data) || count($data)!==2) reject(403,'Segmento inválido.');
    return $data;
}
function playlistRewrite(string $body,string $base,string $initial,array $cfg,string $ticket,string $key): string {
    $body=preg_replace('/^\xEF\xBB\xBF/','',trim($body));
    if (strpos($body,'#EXTM3U')!==0) reject(502,'Lista HLS indisponível.');
    $b=parse_url($base);
    $origin=$b['scheme'].'://'.$b['host'].(isset($b['port'])?':'.$b['port']:'');
    $path=$b['path']??'/';
    $wrap=static function(string $ref,bool $list) use($b,$origin,$path,$initial,$cfg,$ticket,$key):string {
        if ($ref==='' || strlen($ref)>12000) reject(502,'Referência HLS inválida.');
        if (substr($ref,0,2)==='//') $ref=$b['scheme'].':'.$ref;
        if (!parse_url($ref,PHP_URL_SCHEME)) {
            $ref=$origin.($ref[0]==='/'?'':($ref[0]==='?'?$path:substr($path,0,strrpos($path,'/')+1))).$ref;
        }
        $p=parse_url($ref);
        if (($p['host']??'')===$b['host'] && $b['scheme']==='http' && ($p['scheme']??'')==='https'
            && !isset($p['port']) && filter_var($b['host'],FILTER_VALIDATE_IP,FILTER_FLAG_IPV4) && signedDelivery($initial,$origin.$path,$cfg))
            $ref='http:'.substr($ref,6);
        relayRedirect($ref,$initial,$cfg);
        $plain=json_encode([$ref,$list || preg_match('~\.m3u8$~i',$p['path']??'')===1],JSON_UNESCAPED_SLASHES);
        if ($plain===false) reject(502,'Endereço inválido.');
        $iv=substr(hash_hmac('sha256',$plain,$key,true),0,12);
        $cipher=openssl_encrypt($plain,'aes-256-gcm',$key,OPENSSL_RAW_DATA,$iv,$tag,'mx-hls');
        if ($cipher===false) reject(503,'Falha na lista.');
        return 'relay.php?t='.$ticket.'&part='.rtrim(strtr(base64_encode($iv.$tag.$cipher),'+/','-_'),'=');
    };
    $out=[];$variant=false;
    foreach (preg_split('/\r\n|\r|\n/',$body) as $line) {
        $line=trim($line);
        if ($line==='') continue;
        if ($line[0]!=='#') { $out[]=$wrap($line,$variant);$variant=false;continue; }
        if (strpos($line,'#EXT')!==0) continue;
        if (strpos($line,'#EXT-X-STREAM-INF:')===0) $variant=true;
        $list=preg_match('/^#EXT-X-(MEDIA|I-FRAME-STREAM-INF|RENDITION-REPORT):/',$line)===1;
        $out[]=preg_replace_callback('/\bURI="([^"]+)"/',static function($m)use($wrap,$list){return 'URI="'.$wrap($m[1],$list).'"';},$line);
    }
    return implode("\n",$out)."\n";
}
