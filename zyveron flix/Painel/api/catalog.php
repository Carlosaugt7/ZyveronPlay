<?php
declare(strict_types=1);
namespace MaxTv;
require_once __DIR__.'/catalog-index.php';

function extension($value, string $fallback): string {
    $value=strtolower(text($value));
    return preg_match('/^[a-z0-9]{1,8}$/D',$value) ? $value : $fallback;
}
function epgText($value): string {
    $text=text($value);
    $bytes=base64_decode($text,true);
    return $bytes !== false && $bytes !== '' && preg_match('//u',$bytes) && !preg_match('/[\x00-\x08\x0e-\x1f\x7f]/',$bytes) ? $bytes : $text;
}
function mediaItem(string $kind,array $r,array $names=[]): array {
    $key=$kind==='series' ? 'series_id':'stream_id';
    $name=text($r['name'] ?? $r['title'] ?? 'Sem título'); $cat=text($r['category_id'] ?? '');
    return ['kind'=>$kind,'id'=>text($r[$key] ?? ''),'name'=>$name,'categoryId'=>$cat,'category'=>$names[$cat] ?? '',
        'image'=>mediaImage($r['stream_icon'] ?? $r['cover'] ?? $r['movie_image'] ?? ''),'backdrop'=>mediaImage($r['backdrop_path'] ?? ''),
        'plot'=>text($r['plot'] ?? $r['description'] ?? ''),'year'=>substr(text($r['year'] ?? $r['releaseDate'] ?? $r['releasedate'] ?? ''),0,4),
        'rating'=>(float)($r['rating_5based'] ?? $r['rating'] ?? 0),'genre'=>text($r['genre'] ?? ''),'extension'=>extension($r['container_extension'] ?? '',$kind==='live' ? 'm3u8':'mp4'),
        'added'=>(int)($r['added'] ?? $r['last_modified'] ?? 0),'epgChannelId'=>text($r['epg_channel_id'] ?? ''),
        'quality'=>preg_match('/\b(FHD|4K|1080)\b/i',$name) ? 'FHD' : (preg_match('/\b(HD|720)\b/i',$name) ? 'HD':'SD'),
        'trailer'=>preg_match('/^[a-zA-Z0-9_-]{11}$/D',text($r['youtube_trailer'] ?? '')) ? text($r['youtube_trailer']) : ''];
}
final class Catalog {
    private $db; private $fetch; private $key;
    private const ACTIONS=['live'=>['get_live_categories','get_live_streams'],'movie'=>['get_vod_categories','get_vod_streams'],'series'=>['get_series_categories','get_series']];
    public function __construct(\PDO $db, callable $fetch, string $key) {$this->db=$db; $this->fetch=$fetch; $this->key=$key;}
    private function load(string $action,array $params,int $ttl): array {
        return cached($this->db,$this->key.':'.$action.':'.serialize($params),$ttl,function() use($action,$params) {
            try {return ($this->fetch)($action,$params);}
            catch (Failure $e) {
                if ($e->getCode()!==502 || substr($action,-11)!=='_categories') throw $e;
                return ($this->fetch)($action,$params);
            }
        });
    }
    public function run(string $action,array $in): array {
        if ($action === 'epg') {
            $raw=$this->load('get_short_epg',['stream_id'=>identifier($in['id'] ?? ''),'limit'=>'8'],90);
            $result=[]; $now=time();
            foreach (array_slice($raw['epg_listings'] ?? [],0,8) as $i=>$row) {
                $start=(int)($row['start_timestamp'] ?? 0); $end=(int)($row['stop_timestamp'] ?? 0);
                $result[]=['id'=>text($row['id'] ?? $i),'title'=>epgText($row['title'] ?? ''),'description'=>epgText($row['description'] ?? ''),
                    'start'=>$start,'end'=>$end,'now'=>$start<=$now && $now<$end,'progress'=>$end>$start ? max(0,min(100,100*($now-$start)/($end-$start))) : 0];
            }
            return $result;
        }
        $kind=field($in,'kind',8);
        if (!isset(self::ACTIONS[$kind])) reject(422,'Tipo do catálogo inválido.');
        if ($action==='details') return $this->details($kind,identifier($in['id'] ?? ''));
        if (!in_array($action,['categories','catalog'],true)) reject(404,'Ação desconhecida.');
        if ($action==='catalog') {
            $category=field($in,'categoryId',64);
            $storage=catalogStorage($this->db);
            $index=new CatalogIndex($storage,$this->key,$kind,$category);
            $grace=$kind!=='live' && empty($in['prepare']) ? 86400 : 0;
            $page=$index->cachedPage($in);
            if ($page!==null) return $page;
            if ($category!=='') {
                $global=new CatalogIndex($storage,$this->key,$kind,'');
                try {$page=$global->cachedPage($in,$category,$kind==='live'?600:$grace);}
                catch (\PDOException $e) {
                    // Older SQLite builds may lack JSON functions. Load this category directly.
                    if (stripos($e->getMessage(),'json_extract')===false) throw $e;
                    $page=null;
                }
                if ($page!==null && ($page['total']>0 || !empty($in['query']))) return $page;
            }
            if ($grace && ($page=$index->cachedPage($in,'',$grace))!==null) return $page;
            if (!empty($in['readyOnly']) && $category==='' && field($in,'query',160)!=='') {
                // No network request while the full list is being built.
                $key=hash('sha256',$this->key.':'.self::ACTIONS[$kind][0].':'.serialize([]));
                $s=$this->db->prepare('SELECT value FROM cache WHERE id=? AND until_ts>?');
                $s->execute([$key,time()]); $raw=$s->fetchColumn(); $s->closeCursor();
                $cats=$raw===false ? [] : json_decode(gzdecode($raw),true);
                $items=$index->partial($this->key,$kind,$cats?:[],$in['query'],max(1,min(60,(int)($in['limit']??6))));
                return ['items'=>$items,'total'=>count($items),'preparing'=>true];
            }
        }
        $cats=$this->load(self::ACTIONS[$kind][0],[],1800); $names=[]; $list=[];
        foreach($cats as $r){
            if (!is_array($r) || !isset($r['category_id'])) continue;
            $id=text($r['category_id']); $names[$id]=text($r['category_name'] ?? 'Outros'); $list[]=['id'=>$id,'name'=>$names[$id]];
        }
        if ($action==='categories') return $list;
        $params=$category!=='' ? ['category_id'=>$category] : [];
        $fresh=$index->ensure($kind,$category,$names,function(callable $accept) use($kind,$params) {
            $received=false;
            $rows=($this->fetch)(self::ACTIONS[$kind][1],$params,static function(string $chunk) use($accept,&$received) {
                $received=true; $accept($chunk);
            });
            // Older, in-process adapters can still return decoded records.
            if (!$received) {
                $accept('['); $first=true;
                foreach ($rows as $row) {
                    if (!is_array($row)) continue;
                    if (!$first) $accept(',');
                    $accept(json_encode((object)$row,JSON_INVALID_UTF8_SUBSTITUTE|JSON_THROW_ON_ERROR));
                    $first=false;
                }
                $accept(']');
            }
        });
        $page=$index->page($in);$page['stale']=!$fresh;
        return $page;
    }
    private function details(string $kind,string $id): array {
        if ($kind==='live') reject(422,'Use a programação para canais.');
        $series=$kind==='series';
        $raw=$series ? $this->load('get_series_info',['series_id'=>$id],300) : $this->load('get_vod_info',['vod_id'=>$id],300);
        $info=(array)($raw['info'] ?? []); $data=(array)($raw['movie_data'] ?? []);
        if (!$info && !$data) reject(404,'Detalhes indisponíveis.');
        $r=$info+$data; $r[$series?'series_id':'stream_id']=$id; $item=mediaItem($kind,$r);
        $seasons=[];
        foreach(($raw['episodes'] ?? []) as $n=>$rows) {
            if (!is_array($rows)) continue;
            $episodes=[];
            foreach($rows as $row) {
                if (!is_array($row) || !ctype_digit(text($row['id'] ?? ''))) continue;
                $ei=(array)($row['info'] ?? []); $number=(int)($row['episode_num'] ?? 0);
                $still='';
                foreach ([$ei['movie_image']??'', $ei['still_path']??'', $ei['cover_big']??'', $ei['cover']??'', $row['movie_image']??'', $row['cover']??'', $row['stream_icon']??''] as $image) {
                    if (is_string($image) && preg_match('~^/[a-zA-Z0-9_-]+\.(jpg|png|webp)$~iD',$image)) $image='https://image.tmdb.org/t/p/w500'.$image;
                    $still=mediaImage($image);
                    if ($still!=='') break;
                }
                $episodes[]=['id'=>(string)$row['id'],'number'=>$number,'season'=>(int)($row['season'] ?? $n),'name'=>text($row['title'] ?? ('Episódio '.$number)),
                    'image'=>$still,'plot'=>text($ei['plot'] ?? ''),'duration'=>text($ei['duration'] ?? $ei['duration_secs'] ?? ''),'extension'=>extension($row['container_extension'] ?? '','mp4')];
            }
            if ($episodes) {usort($episodes,static function($a,$b){return $a['number'] <=> $b['number'];});$seasons[]=['number'=>(int)$n,'episodes'=>$episodes];}
        }
        usort($seasons,static function($a,$b){return $a['number']<=>$b['number'];});
        return ['item'=>$item,'seasons'=>$seasons];
    }
}
function tlsAvailable(string $url): bool {
    $host=(string)parse_url($url,PHP_URL_HOST); $port=(int)(parse_url($url,PHP_URL_PORT) ?: 443);
    $ip=publicV4($host);
    $ch=curl_init($url);
    curl_setopt_array($ch,[CURLOPT_NOBODY=>true,CURLOPT_RETURNTRANSFER=>true,CURLOPT_PROTOCOLS=>CURLPROTO_HTTPS,
        CURLOPT_CONNECTTIMEOUT=>3,CURLOPT_TIMEOUT=>5,CURLOPT_FOLLOWLOCATION=>false,CURLOPT_PROXY=>'',
        CURLOPT_SSL_VERIFYPEER=>true,CURLOPT_SSL_VERIFYHOST=>2,CURLOPT_RESOLVE=>[$host.':'.$port.':'.$ip]]);
    $ok=curl_exec($ch)!==false; $http=(int)curl_getinfo($ch,CURLINFO_RESPONSE_CODE); curl_close($ch);
    return $ok && $http>=200 && $http<300;
}
function probeMedia(string $url, string $host, int $port): array {
    $ip=publicV4($host); $prefix='';
    $ch=curl_init($url);
    curl_setopt_array($ch,[CURLOPT_FOLLOWLOCATION=>false,CURLOPT_RANGE=>'0-511',CURLOPT_CONNECTTIMEOUT=>3,CURLOPT_TIMEOUT=>7,
        CURLOPT_USERAGENT=>'MAX-WebPlayer/1.0',CURLOPT_PROTOCOLS=>CURLPROTO_HTTP|CURLPROTO_HTTPS,CURLOPT_PROXY=>'',
        CURLOPT_SSL_VERIFYPEER=>true,CURLOPT_SSL_VERIFYHOST=>2,CURLOPT_RESOLVE=>[$host.':'.$port.':'.$ip],
        CURLOPT_WRITEFUNCTION=>static function($handle,string $chunk) use(&$prefix): int {
            $prefix.=substr($chunk,0,max(0,512-strlen($prefix)));
            return strlen($prefix)>=512 ? 0 : strlen($chunk);
        }]);
    curl_exec($ch);
    $status=(int)curl_getinfo($ch,CURLINFO_RESPONSE_CODE); $next=(string)curl_getinfo($ch,CURLINFO_REDIRECT_URL);
    $type=(string)curl_getinfo($ch,CURLINFO_CONTENT_TYPE); curl_close($ch);
    return [$status,$next,$type,$prefix];
}
// Follow the provider's per-file redirect chain. Only return media actually sampled over TLS.
function signedMediaUrl(array $a, array $cfg, string $upstream): string {
    $direct=$cfg['direct_cdn_hosts'] ?? [];
    if (!$direct || !function_exists(__NAMESPACE__.'\\relayOrigin')) return '';
    $original=$a['server']['api'];
    $credentialOrig = array_merge([$original], $cfg['metadata_redirects'][$original] ?? []);
    $url=$upstream;
    try {
        for ($hop=0; $hop<6; $hop++) {
            list($host,$port)=relayOrigin($url,$cfg);
            $p=parse_url($url);
            $origin=$p['scheme'].'://'.$host.(isset($p['port']) && !($port===80 && $p['scheme']==='http') && !($port===443 && $p['scheme']==='https') ? ':'.$port : '');
            $isSigned=!in_array($origin,$credentialOrig,true);
            if ($isSigned) {
                $clear=rawurldecode(rawurldecode($url));
                if (strpos($clear,$a['username'])!==false || strpos($clear,$a['password'])!==false) return '';
            }
            if ($isSigned && in_array($host,$direct,true) && $p['scheme']==='http' && $port===80) {
                $url='https://'.$host.($p['path'] ?? '/').(isset($p['query']) ? '?'.$p['query'] : '');
                $port=443;
            }
            list($status,$next,$type,$bytes)=probeMedia($url,$host,$port);
            if ($hop===0 && in_array($status,[0,408,500,502,503,504],true)) {
                $fallback=approvedMediaFallback($url,$cfg);
                if ($fallback!=='') { $url=$fallback; continue; }
            }
            if (in_array($status,[0,408,500,502,503,504],true))
                list($status,$next,$type,$bytes)=probeMedia($url,$host,$port);
            if ($next && in_array($status,[301,302,303,307,308],true)) {
                $cdn=rotatingMediaHost($host,$next,$cfg['media_cdn_accounts'] ?? []);
                if ($cdn!=='') {
                    // Approval is local to this signed URL probe. The relay keeps its exact host list.
                    $cfg['relay_hosts'][]=$cdn;
                    $direct[]=$cdn;
                }
                $url=$next;
                continue;
            }
            $media=$bytes!=='' && (preg_match('~^(video|audio)/~i',$type) || substr($bytes,4,4)==='ftyp');
            if ($isSigned && in_array($host,$direct,true) && substr($url,0,8)==='https://' && in_array($status,[200,206],true) && $media) return $url;
            break;
        }
    } catch (Failure $ignored) { /* The authenticated relay can report the original source error. */ }
    return '';
}
function playback(array $a,array $in,\PDO $db,array $cfg): array {
    $kind=field($in,'kind',10); $id=identifier($in['id'] ?? '');
    $segments=['live'=>'live','movie'=>'movie','episode'=>'series'];
    if (!isset($segments[$kind])) reject(422,'Tipo de reprodução inválido.');
    $live=$kind==='live'; $ext=extension(field($in,'extension',8),$live?'m3u8':'mp4');
    if ($live && !in_array($ext,['m3u8','ts'],true)) $ext='m3u8';
    $server=$a['server'];
    $path='/'.$segments[$kind].'/'.rawurlencode($a['username']).'/'.rawurlencode($a['password']).'/'.$id.'.';
    $signedProvider=!empty($cfg['signed_delivery'][strtolower((string)parse_url($server['origin'],PHP_URL_HOST))]);
    $direct=$server['api']===$server['origin'];
    if (!$signedProvider && !$direct) $direct=cached($db,'media-tls:'.$a['key'].':'.$kind.':'.$id.':'.$ext,180,static function() use($server,$path,$ext){return tlsAvailable($server['origin'].$path.$ext);});
    $relay=$signedProvider || !$direct;
    $prefix=($signedProvider || $direct ? $server['origin'] : $server['api']).$path;
    // Only build variants on the provider's canonical item path. Signed URLs are opaque.
    $formats=$live ? ($relay || $ext==='ts' ? ['ts','m3u8'] : ['m3u8','ts'])
                   : array_unique([$ext,'mp4','mkv','m3u8','webm','avi']);
    $sources=[];
    foreach ($formats as $format) {
        $url=$relay ? relayUrl($db,$cfg,$prefix.$format) : $prefix.$format;
        $engine=$format==='m3u8'?'hls':($format==='ts'?'mpegts':'native');
        $sources[]=['url'=>$url,'engine'=>$engine,'quality'=>$format==='m3u8'?'HLS':($format==='ts'?'MPEG-TS':strtoupper($format))];
    }
    if ($signedProvider && !$live && $ext!=='m3u8') {
        // Same original file through MX if direct delivery is incompatible with this TV.
        $proxy=$sources[0];$proxy['url'].='&via=relay';$proxy['quality']='Compatível';
        array_splice($sources,1,0,[$proxy]);
    }
    if ($relay && !$signedProvider && !$live && $ext!=='m3u8') {
        if (session_status()===PHP_SESSION_ACTIVE) session_write_close();
        $signed=signedMediaUrl($a,$cfg,$prefix.$ext);
        if ($signed!=='') array_unshift($sources,['url'=>$signed,'engine'=>$sources[0]['engine'],'quality'=>'Direto']);
    }
    $first=array_shift($sources);
    return $first+['isLive'=>$live,'alternatives'=>$sources];
}
