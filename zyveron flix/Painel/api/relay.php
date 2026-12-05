<?php
declare(strict_types=1);
namespace MaxTv;
require_once __DIR__.'/runtime.php';
require_once __DIR__.'/relay-lib.php';
ini_set('display_errors', '0');
header('Cache-Control: no-store, private');
header('Referrer-Policy: no-referrer');
header('X-Content-Type-Options: nosniff');
header("Content-Security-Policy: default-src 'none'; sandbox");
// Um player MSX nativo pode consultar a faixa de bytes sem os cookies do navegador.
header('Access-Control-Allow-Origin: *');
try {
    $method = $_SERVER['REQUEST_METHOD'] ?? '';
    if (!in_array($method, ['GET','HEAD'], true)) reject(405, 'Método inválido.');
    $cfg = require __DIR__.'/settings.php';
    $db = storage($cfg);
    require_once __DIR__.'/tenant.php';
    $cfg=installationSettings($cfg,$db);
    $ticket = (string)($_GET['t'] ?? '');
    $url = relayRead($db, $ticket);
    if (isset($_GET['diagnostic'])) {
        header('Content-Type: application/json');
        echo json_encode(['result'=>mediaResult($db,$ticket)]);exit;
    }
    require_once __DIR__.'/diagnostics.php';
    $reportRoute=diagRoute($ticket);
    if($reportRoute && ($_GET['via']??'')==='relay')$reportRoute['format']='Compatível';
    if($reportRoute && ($_GET['mode']??'')==='mse')$reportRoute['format']='MSE';
    $initial = $url;
    $signedHop = false;
    $checked = time();
    $range = $_SERVER['HTTP_RANGE'] ?? '';
    if ($range !== '' && !preg_match('/^bytes=(?:[0-9]{1,18}-[0-9]{0,18}|-[0-9]{1,18})$/D',$range)) reject(416, 'Faixa inválida.');
    $ext = strtolower(pathinfo((string)parse_url($url,PHP_URL_PATH),PATHINFO_EXTENSION));
    $vod = preg_match('~/(movie|series)/~', (string)parse_url($url,PHP_URL_PATH)) === 1;
    $signedProvider=!empty($cfg['signed_delivery'][strtolower((string)parse_url($initial,PHP_URL_HOST))]);
    $playlist=$ext==='m3u8';
    $child=isset($_GET['part']);
    if ($child) {
        if (!$playlist) reject(400,'Lista inválida.');
        list($url,$playlist)=playlistChild(playlistKey($db,$ticket),(string)$_GET['part']);
        // Only authenticated child references generated from an approved manifest reach here.
        $cfg['relay_hosts'][]=strtolower((string)parse_url($url,PHP_URL_HOST));
        relayRedirect($url,$initial,$cfg);
        $ext=strtolower(pathinfo((string)parse_url($url,PHP_URL_PATH),PATHINFO_EXTENSION));
    }
    if ($playlist) $range='';
    if ($child || $playlist) $vod=false;
    $requested=$range;
    $alternate=($_GET['via']??'')==='relay';
    $probeSize=$vod && ($method==='HEAD' || strpos($range,'bytes=-')===0);
    if ($vod) $range=$probeSize?'bytes=0-0':movieRequestRange($range,$alternate,$signedProvider);
    $mime = ['m4s'=>'video/iso.segment','aac'=>'audio/aac','ts'=>'video/mp2t','mp4'=>'video/mp4','m4v'=>'video/mp4','mkv'=>'video/x-matroska','avi'=>'video/x-msvideo','webm'=>'video/webm','mov'=>'video/quicktime'][$ext] ?? 'application/octet-stream';
    $cachedDelivery=false;
    if ($signedProvider && $vod) {
        $candidate=deliveryCache($db,$ticket);
        if ($candidate!=='' && signedDelivery($initial,$candidate,$cfg)) {
            $url=$candidate;$cachedDelivery=true;
            $cfg['relay_hosts'][]=strtolower((string)parse_url($url,PHP_URL_HOST));
        }
    }
    $sent = false;
    $retriedVod = false;
    $lengthHeaders = ['content-length'=>'Content-Length','content-range'=>'Content-Range','accept-ranges'=>'Accept-Ranges'];
    while (ob_get_level()) ob_end_clean();
    for ($hop = 0; $hop < 5; $hop++) {
        list($host,$port) = relayOrigin($url,$cfg);
        $ip = publicV4($host);
        $headers = []; $status = 0;
        $c = curl_init($url);
        $remaining=null;$manifest='';
        $emit = static function () use (&$sent,&$status,&$headers,$mime,$lengthHeaders,$range,&$remaining,$signedHop,$vod,$db,$ticket,$url,$method,$reportRoute): void {
            if ($sent) return;
            // Some CDNs honor the start offset but ignore the requested end.
            if ($status===206 && preg_match('/^bytes=(\d+)-(\d+)$/D',$range,$wanted)
                && preg_match('~^bytes (\d+)-(\d+)/(\d+)$~iD',$headers['content-range']??'',$actual)
                && $actual[1]===$wanted[1] && (int)$actual[2]>(int)$wanted[2]) {
                $remaining=(int)$wanted[2]-(int)$wanted[1]+1;
                $headers['content-range']='bytes '.$wanted[1].'-'.$wanted[2].'/'.$actual[3];
                $headers['content-length']=(string)$remaining;
            }
            if ($vod && $status===206) $headers['accept-ranges']='bytes';
            if ($signedHop && $vod && filter_var(parse_url($url,PHP_URL_HOST),FILTER_VALIDATE_IP,FILTER_FLAG_IPV4)) {
                try {deliveryCache($db,$ticket,$url);} catch (\Throwable $ignored) {}
            }
            if ($vod && $method==='GET') {
                try { if (mediaResult($db,$ticket)!=='') mediaResult($db,$ticket,''); } catch (\Throwable $ignored) {}
            }
            diagTransport($reportRoute,$method,$range,'início da resposta',$status,0,0,0,$headers['content-range']??'');
            http_response_code($status);
            header('Content-Type: '.$mime);
            foreach ($lengthHeaders as $key=>$name) {
                if (isset($headers[$key]) && preg_match('~^[a-zA-Z0-9 */-]+$~D',$headers[$key])) header($name.': '.$headers[$key]);
            }
            $sent = true;
        };
        curl_setopt_array($c, [
            CURLOPT_NOBODY => $method==='HEAD' && !$probeSize, CURLOPT_FOLLOWLOCATION=>false,
            CURLOPT_PROTOCOLS=>CURLPROTO_HTTP|CURLPROTO_HTTPS, CURLOPT_PROXY=>'',
            CURLOPT_SSL_VERIFYPEER=>true, CURLOPT_SSL_VERIFYHOST=>2,
            CURLOPT_RESOLVE=>[$host.':'.$port.':'.$ip], CURLOPT_CONNECTTIMEOUT=>7,
            CURLOPT_TIMEOUT=>14400, CURLOPT_LOW_SPEED_TIME=>25, CURLOPT_LOW_SPEED_LIMIT=>128,
            CURLOPT_USERAGENT=>'MAX-WebPlayer/1.0', CURLOPT_HTTPHEADER=>$range ? ['Range: '.$range] : [],
            CURLOPT_HEADERFUNCTION=>static function ($handle,$line) use (&$headers,&$status): int {
                if (preg_match('~^HTTP/\S+ (\d{3})~',$line,$m)) { $headers=[]; $status=(int)$m[1]; }
                elseif (strpos($line,':')!==false) { list($key,$val)=explode(':',$line,2); $headers[strtolower(trim($key))]=trim($val); }
                return strlen($line);
            },
            CURLOPT_WRITEFUNCTION=>static function ($handle,$chunk) use (&$status,$emit,&$checked,$db,$ticket,&$remaining,$playlist,&$manifest,$probeSize): int {
                if ($status!==200 && $status!==206) return 0;
                if ($probeSize) return 0;
                if (time()-$checked > 20) {
                    $checked = time();
                    try { relayRead($db,$ticket); } catch (\Throwable $ended) { return 0; }
                }
                if ($playlist) {
                    if (strlen($manifest)+strlen($chunk)>2097152) return 0;
                    $manifest.=$chunk;return strlen($chunk);
                }
                $emit();
                if ($remaining!==null) {
                    $chunk=substr($chunk,0,$remaining); $remaining-=strlen($chunk);
                    echo $chunk;flush();if ($remaining<=0) return 0;
                } else {echo $chunk;flush();}
                return connection_aborted() ? 0 : strlen($chunk);
            }
        ]);
        $ok=curl_exec($c); $errno=relayRetryErrno($status,curl_errno($c));
        diagTransport($reportRoute,$method,$range,$url===$initial?'origem':'entrega',$status,$errno,
            (int)round(1000*curl_getinfo($c,CURLINFO_TOTAL_TIME)),(int)curl_getinfo($c,CURLINFO_SIZE_DOWNLOAD),$headers['content-range']??'');
        curl_close($c);
        if ($sent) exit;
        if ($probeSize && in_array($status,[200,206],true)) {
            $size=0;
            if (preg_match('~^bytes \d+-\d+/(\d+)$~iD',$headers['content-range']??'',$m)) $size=(int)$m[1];
            elseif ($status===200) $size=(int)($headers['content-length']??0);
            if ($size<=0) reject(502,'O provedor não informou o tamanho do vídeo.');
            $start=0;$end=$size-1;
            if (preg_match('/^bytes=-(\d+)$/D',$requested,$m)) $start=max(0,$size-(int)$m[1]);
            elseif (preg_match('/^bytes=(\d+)-(\d*)$/D',$requested,$m)) {
                $start=(int)$m[1]; if ($m[2]!=='') $end=min($end,(int)$m[2]);
            }
            if ($start>$end) { header('Content-Range: bytes */'.$size);reject(416,'Faixa inválida.'); }
            if ($method==='HEAD') {
                header('Content-Type: '.$mime);header('Accept-Ranges: bytes');
                // Mirror GET. A full-file Content-Length is rejected by shared hosting
                // even for HEAD. Content-Range supplies the actual total to the TV.
                $interval=movieRequestRange("bytes=$start-$end",$alternate,$signedProvider);
                $end=(int)substr($interval,strpos($interval,'-')+1);
                diagTransport($reportRoute,$method,$requested,'resposta HEAD',206,0,0,0,"bytes $start-$end/$size");
                http_response_code(206);header("Content-Range: bytes $start-$end/$size");
                header('Content-Length: '.($end-$start+1));exit;
            }
            $range=movieRequestRange("bytes=$start-$end",$alternate,$signedProvider);
            $probeSize=false;$hop--;continue;
        }
        if ($cachedDelivery && !in_array($status,[200,206],true)) {
            deliveryCache($db,$ticket,'');$cachedDelivery=false;$url=$initial;$hop=-1;continue;
        }
        // Some provider nodes issue an IP URL with no valid certificate.
        // Only the opaque media ticket may use HTTP on that same public IP.
        if ($signedHop && $hop===1 && $status===0 && in_array($errno,[35,51,60],true)
            && filter_var($host,FILTER_VALIDATE_IP,FILTER_FLAG_IPV4) && strpos($url,'https://')===0) {
            $parts=parse_url($url);
            $url='http://'.$host.$parts['path'].(isset($parts['query'])?'?'.$parts['query']:'');
            continue;
        }
        if (!$child && $hop===0 && $url===$initial) {
            $plain=optionalHttp($url,$cfg['http_metadata_origins']??[],$status,$errno);
            if ($plain!=='') { $url=$plain; $hop=-1; continue; }
        }
        if (!$child && $hop===0 && in_array($status,[0,408,500,502,503,504],true)) {
            $fallback=approvedMediaFallback($url,$cfg);
            if ($fallback!=='') { $url=$fallback; continue; }
        }
        if ($vod && !$retriedVod && $hop < 4 && in_array($status,[0,408,502,503,504],true)) {
            $retriedVod = true;
            $hop--;
            continue;
        }
        if ($status===200 || $status===206) {
            if ($ok === false) reject(502,'A origem interrompeu a transmissão.');
            if ($playlist) {
                $result=$method==='HEAD'?'':playlistRewrite($manifest,$url,$initial,$cfg,$ticket,playlistKey($db,$ticket));
                header('Content-Type: application/vnd.apple.mpegurl');
                echo $result; exit;
            }
            $emit(); exit;
        }
        if (in_array($status,[301,302,303,307,308],true) && isset($headers['location'])) {
            $next = $headers['location'];
            if (substr($next,0,1)==='/' && substr($next,0,2)!=='//') {
                $next = parse_url($url,PHP_URL_SCHEME).'://'.$host.':'.$port.$next;
            }
            if (!$child && $hop===0 && signedDelivery($initial,$next,$cfg)) {
                $cfg['relay_hosts'][]=strtolower((string)parse_url($next,PHP_URL_HOST));
                $signedHop=true;
                $dest=parse_url($next);
                if ($vod && !filter_var($dest['host'],FILTER_VALIDATE_IP)) {
                    publicV4($dest['host']);
                    $secure='https://'.$dest['host'].$dest['path'].(isset($dest['query'])?'?'.$dest['query']:'');
                    if (empty($_GET['via'])) {
                        header('Location: '.$secure,true,307);exit;
                    }
                    // The fallback uses the original signed delivery URL supplied by this provider.
                }
            }
            if ($vod) {
                $cdn=rotatingMediaHost($host,$next,$cfg['media_cdn_accounts'] ?? []);
                if ($cdn!=='') {
                    $cfg['relay_hosts'][]=$cdn;
                    $cfg['direct_cdn_hosts'][]=$cdn;
                }
            }
            relayRedirect($next,$initial,$cfg);
            $url = $vod ? directCdnTls($next,$cfg) : $next; continue;
        }
        $stage=$hop===0?'origem':'entrega';
        $reason=$status?'HTTP '.$status:'conexão '.$errno;
        if ($vod) {
            try { mediaResult($db,$ticket,$stage.'-'.$status.'-'.$errno); } catch (\Throwable $ignored) {}
        }
        header('X-MX-Media-Error: '.$stage.'-'.$status.'-'.$errno);
        reject(in_array($status,[403,404,416,429],true) ? $status : 502, 'Falha na '.$stage.' do vídeo ('.$reason.').');
    }
    reject(502,'Muitos redirecionamentos de vídeo.');
} catch (\Throwable $e) {
    if (!headers_sent()) {
        http_response_code($e instanceof Failure ? (int)$e->getCode() : 503);
        header('Content-Type: text/plain; charset=utf-8');
        echo $e instanceof Failure ? $e->getMessage() : 'Transmissão indisponível.';
    }
}
