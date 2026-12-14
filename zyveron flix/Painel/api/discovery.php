<?php
declare(strict_types=1);
namespace MaxTv;

function discover(array $in,array $cfg,\PDO $db): array {
    $kind=field($in,'service',24);
    if($kind==='karaoke_search') return discoverKaraokeSearch($in,$db);
    if($kind==='karaoke_session') return discoverKaraokeSession($in,$db);

    if(!in_array($kind,['youtube','music'],true) || empty($cfg['services'][$kind]))reject(404,'Serviço indisponível.');
    $query=trim(field($in,'query',180));
    if($query==='')reject(422,'Digite um título ou artista.');
    $key=$cfg['youtube_key']??'';

    rate($db,'discovery-v2:'.($_SERVER['REMOTE_ADDR']??''),40,60);
    return cached($db,'discovery-v2:'.$kind.':'.$query,1800,static function()use($kind,$query,$key){
        $out=[];
        if($kind==='youtube'){
            if(!$key)return publicVideos($query);
            $url='https://www.googleapis.com/youtube/v3/search?'.http_build_query(['part'=>'snippet','type'=>'video','videoEmbeddable'=>'true','regionCode'=>'BR','maxResults'=>18,'q'=>$query,'key'=>$key]);
            $data=httpJson($url);
            foreach($data['items']??[] as $i){
                $id=$i['id']['videoId']??'';
                if(!preg_match('/^[a-zA-Z0-9_-]{11}$/D',$id))continue;
                $s=$i['snippet'];
                $out[]=['id'=>$id,'type'=>'youtube','title'=>html_entity_decode($s['title'],ENT_QUOTES|ENT_HTML5,'UTF-8'),'artist'=>$s['channelTitle'],'image'=>'https://i.ytimg.com/vi/'.$id.'/mqdefault.jpg'];
            }
        }else{
            $data=httpJson('https://itunes.apple.com/search?country=BR&media=music&entity=song&limit=24&term='.rawurlencode($query));
            foreach($data['results']??[] as $s){
                if(empty($s['previewUrl']) || empty($s['trackId']))continue;
                $out[]=['id'=>(string)$s['trackId'],'type'=>'preview','title'=>$s['trackName'],'artist'=>$s['artistName'],'album'=>$s['collectionName']??'','image'=>$s['artworkUrl100']??'','url'=>mediaImage($s['previewUrl']),'store'=>mediaImage($s['trackViewUrl']??'')];
            }
        }
        return $out;
    });
}

function karaokeNormalize(string $s): string {
    $s=mb_strtolower($s,'UTF-8');
    $s=str_replace(['&','á','à','â','ã','é','ê','í','ó','ô','õ','ú','ç'],[' e ','a','a','a','a','e','e','i','o','o','o','u','c'],$s);
    $s=preg_replace('/[^a-z0-9 ]+/',' ',$s)??$s;
    return trim(preg_replace('/\s+/',' ',$s)??$s);
}

function karaokeParseDurationSec(string $dur): int {
    $parts=array_values(array_filter(explode(':',trim($dur)),static fn($x)=>is_numeric($x)));
    if(count($parts)===2)return ((int)$parts[0])*60 + (int)$parts[1];
    if(count($parts)===3)return ((int)$parts[0])*3600 + ((int)$parts[1])*60 + (int)$parts[2];
    return 0;
}

function karaokeFilterVideos(array $raw,string $title,int $targetDurSec): array {
    $pos=['karaoke','karaokê','videoke','videokê','playback','instrumental','sem voz','backing track','off vocal'];
    $neg=['clipe oficial','official video','official music video','dvd ','cover','show completo','pot-pourri','medley','react'];
    $scored=[];
    $reqLive=(stripos($title,'ao vivo')!==false || stripos($title,'live')!==false);

    foreach($raw as $item){
        if(!is_array($item) || empty($item['id']))continue;
        $tLow=mb_strtolower((string)($item['title']??''),'UTF-8');
        $cLow=mb_strtolower((string)($item['artist']??''),'UTF-8');
        $comb=$tLow.' '.$cLow;
        $hasPos=false;
        foreach($pos as $tok){if(str_contains($comb,$tok)){$hasPos=true;break;}}
        if(!$hasPos)continue;
        $hasNeg=false;
        foreach($neg as $tok){if(str_contains($tLow,$tok)){$hasNeg=true;break;}}
        if($hasNeg && !str_contains($tLow,'karaok') && !str_contains($tLow,'playback'))continue;

        $score=0;
        if(str_contains($tLow,'karaoke') || str_contains($tLow,'karaokê'))$score+=50;
        if(str_contains($tLow,'playback') || str_contains($tLow,'instrumental'))$score+=35;
        if(str_contains($tLow,'sem voz') || str_contains($tLow,'backing track'))$score+=30;
        if(str_contains($tLow,'tom original') || str_contains($tLow,'versão original') || str_contains($tLow,'versao original'))$score+=20;
        if(str_contains($cLow,'karaoke') || str_contains($cLow,'karaokê') || str_contains($cLow,'playback'))$score+=20;
        if(str_contains($tLow,'com voz') || str_contains($tLow,'guia vocal') || str_contains($tLow,'c/ voz'))$score-=50;
        if(str_contains($tLow,'ao vivo') && !$reqLive)$score-=18;

        $candDur=karaokeParseDurationSec((string)($item['duration']??''));
        if($targetDurSec>30 && $candDur>30){
            $diff=abs($candDur-$targetDurSec);
            if($diff<=3)$score+=38;
            elseif($diff<=8)$score+=22;
            elseif($diff<=15)$score+=8;
            else $score-=25;
        }
        $item['durationSec']=$candDur;
        $item['karaokeScore']=$score;
        $scored[]=$item;
    }
    usort($scored,static fn($a,$b)=>($b['karaokeScore']??0)<=>($a['karaokeScore']??0));
    return $scored;
}

function karaokeHttpGetJson(string $url): array {
    $ch=curl_init($url);
    curl_setopt_array($ch,[
        CURLOPT_RETURNTRANSFER=>true,
        CURLOPT_TIMEOUT=>8,
        CURLOPT_CONNECTTIMEOUT=>4,
        CURLOPT_HTTPHEADER=>['Accept: application/json','User-Agent: ZyveronFlixKaraoke/1.0']
    ]);
    $raw=curl_exec($ch);
    $code=(int)curl_getinfo($ch,CURLINFO_RESPONSE_CODE);
    if(!$raw || $code<200 || $code>=300)return [];
    $dec=json_decode($raw,true);
    return is_array($dec)?$dec:[];
}

function discoverKaraokeSearch(array $in,\PDO $db): array {
    $query=trim(field($in,'query',180));
    if($query==='')reject(422,'Digite o nome da música ou artista.');
    rate($db,'discovery-ksearch:'.($_SERVER['REMOTE_ADDR']??''),45,60);

    return cached($db,'karaoke-search-v1:'.$query,1800,static function()use($query){
        $clean=trim(preg_replace('/\bkaraok[eê]\b/iu','',$query)??$query);
        if($clean==='')$clean=$query;
        $out=[]; $seen=[];

        $data=karaokeHttpGetJson('https://itunes.apple.com/search?country=BR&media=music&entity=song&limit=20&term='.rawurlencode($clean));
        foreach($data['results']??[] as $s){
            $title=trim((string)($s['trackName']??''));
            $artist=trim((string)($s['artistName']??''));
            $tid=(int)($s['trackId']??0);
            if($title==='' || $artist==='' || $tid<=0)continue;
            $key=karaokeNormalize($title).'|'.karaokeNormalize($artist);
            if(isset($seen[$key]))continue;
            $seen[$key]=true;
            $durMs=(int)($s['trackTimeMillis']??0);
            $durStr='';
            if($durMs>0){
                $sec=(int)floor($durMs/1000);
                $durStr=sprintf('%d:%02d',(int)floor($sec/60),$sec%60);
            }
            $img=str_replace(['100x100bb','http://'],['300x300bb','https://'],(string)($s['artworkUrl100']??''));
            $out[]=['id'=>'it_'.$tid,'videoId'=>'','title'=>$title,'artist'=>$artist,'duration'=>$durStr,'image'=>$img];
        }
        if(count($out)>=6)return $out;

        try{
            $ytRaw=publicVideos($clean.' karaoke instrumental');
            $filtered=karaokeFilterVideos($ytRaw,$clean,0);
            foreach($filtered as $v){
                if(count($out)>=20)break;
                $vid=(string)$v['id'];
                $rawTitle=(string)($v['title']??'');
                $cleanedTitle=trim(preg_replace(['/\(?\[?\s*karaok[eê].*?\)?\]?/iu','/\(?\[?\s*(instrumental|playback|com letra|hd|oficial).*?\)?\]?/iu'],'',$rawTitle)??$rawTitle," -–|•");
                if($cleanedTitle==='')$cleanedTitle=$rawTitle;
                $out[]=[
                    'id'=>'yt_'.$vid,'videoId'=>$vid,'title'=>$cleanedTitle,
                    'artist'=>(string)($v['artist']??'Karaokê'),
                    'duration'=>(string)($v['duration']??''),
                    'image'=>(string)($v['image']??'https://i.ytimg.com/vi/'.$vid.'/mqdefault.jpg')
                ];
            }
        }catch(\Throwable $ignored){}
        return $out;
    });
}

function discoverKaraokeSession(array $in,\PDO $db): array {
    $rawQuery=trim(field($in,'query',500));
    $meta=json_decode($rawQuery,true);
    if(!is_array($meta))$meta=['title'=>$rawQuery,'artist'=>'','durationSec'=>0,'videoId'=>''];
    $title=trim((string)($meta['title']??''));
    $artist=trim((string)($meta['artist']??''));
    $targetDur=(int)($meta['durationSec']??0);
    $directVid=trim((string)($meta['videoId']??''));
    if($title==='')reject(422,'Música inválida.');

    rate($db,'discovery-ksess:'.($_SERVER['REMOTE_ADDR']??''),45,60);
    $cacheKey='karaoke-sess-v1:'.$title.'|'.$artist.'|'.$targetDur.'|'.$directVid;

    return cached($db,$cacheKey,1800,static function()use($title,$artist,$targetDur,$directVid){
        $cleanTitle=trim(preg_replace(['/\(feat\..*?\)/iu','/\[.*?\]/'],'',explode(' - ',$title)[0])??$title);
        $baseNoParens=trim(preg_replace('/\(.*?\)/','',$cleanTitle)??$cleanTitle)?:$cleanTitle;
        $fullArtist=strcasecmp($artist,'Karaokê')===0 ? '' : trim(preg_replace('/\(feat\..*?\)/iu','',$artist)??$artist);
        $fullArtist=trim(explode(' feat.',explode(' ft.',$fullArtist)[0])[0]);

        // 1) Busca vídeos estritamente Karaokê/Instrumental
        $queries=[trim($baseNoParens.' '.$fullArtist.' karaokê'),trim($baseNoParens.' '.$fullArtist.' playback instrumental')];
        $videos=[]; $seenVids=[];
        if($directVid!=='' && preg_match('/^[a-zA-Z0-9_-]{11}$/D',$directVid)){
            $seenVids[$directVid]=true;
            $videos[]=['id'=>$directVid,'title'=>$title.' (Karaokê)','durationSec'=>$targetDur,'karaokeScore'=>70];
        }
        foreach($queries as $q){
            try{
                $raw=publicVideos($q);
                $ranked=karaokeFilterVideos($raw,$baseNoParens,$targetDur);
                foreach($ranked as $rv){
                    if(!isset($seenVids[$rv['id']])){$seenVids[$rv['id']]=true;$videos[]=$rv;}
                }
                if(count($videos)>=6)break;
            }catch(\Throwable $ignored){}
        }

        // 2) Busca candidatos de letras sincronizadas na LRCLIB (com variantes "&" e "e" para duplas brasileiras)
        $artVariants=[];
        if($fullArtist!==''){
            $artVariants[]=$fullArtist;
            if(str_contains($fullArtist,'&'))$artVariants[]=trim(preg_replace('/\s+/',' ',str_replace('&',' e ',$fullArtist))??$fullArtist);
            elseif(preg_match('/\s+e\s+/i',$fullArtist))$artVariants[]=trim(preg_replace('/\s+e\s+/i',' & ',$fullArtist)??$fullArtist);
        }
        $lrcUrls=[];
        foreach($artVariants as $av){
            $lrcUrls[]='https://lrclib.net/api/search?track_name='.rawurlencode($baseNoParens).'&artist_name='.rawurlencode($av);
        }
        $lrcUrls[]='https://lrclib.net/api/search?q='.rawurlencode(trim($baseNoParens.' '.$fullArtist));

        $normTitle=karaokeNormalize($baseNoParens);
        $normArt=karaokeNormalize($fullArtist);
        $artTokens=array_values(array_filter(explode(' ',$normArt),static fn($t)=>strlen($t)>=3));

        $lrcList=[]; $seenHashes=[];
        foreach($lrcUrls as $lu){
            $arr=karaokeHttpGetJson($lu);
            foreach($arr as $obj){
                if(!is_array($obj))continue;
                $synced=trim((string)($obj['syncedLyrics']??''));
                $plain=trim((string)($obj['plainLyrics']??''));
                if($synced==='' && $plain==='')continue;
                $h=md5($synced?:$plain);
                if(isset($seenHashes[$h]))continue;
                $seenHashes[$h]=true;

                $rTrack=(string)($obj['trackName']??'');
                $rArt=(string)($obj['artistName']??'');
                $rAlb=(string)($obj['albumName']??'');
                $nrTrack=karaokeNormalize($rTrack);
                $nrArt=karaokeNormalize($rArt);

                $qual=0;
                if($nrTrack===$normTitle)$qual+=40;
                elseif(str_contains($nrTrack,$normTitle) || str_contains($normTitle,$nrTrack))$qual+=22;
                else continue;

                if($artTokens){
                    $hits=0;
                    foreach($artTokens as $tk){if(str_contains($nrArt,$tk))$hits++;}
                    if($hits===0)continue;
                    $qual+=(int)floor(($hits*25)/count($artTokens));
                    if($nrArt===$normArt)$qual+=20;
                }
                $isLive=(stripos($rTrack,'ao vivo')!==false || stripos($rTrack,'live')!==false || stripos($rAlb,'ao vivo')!==false || stripos($rAlb,'live')!==false);
                $validSynced=str_contains($synced,'[0')?$synced:'';
                $lrcDur=(int)round((float)($obj['duration']??0));
                $lrcList[]=['synced'=>$validSynced,'plain'=>$plain,'durationSec'=>$lrcDur,'isLive'=>$isLive,'quality'=>$qual];
            }
            $syncedCount=count(array_filter($lrcList,static fn($x)=>$x['synced']!==''));
            if($syncedCount>=6)break;
        }

        // 3) Pareamento Ótimo Vídeo Karaokê x Versão .LRC por duração
        $syncedList=array_values(array_filter($lrcList,static fn($x)=>$x['synced']!==''));
        $bestPlain=$lrcList[0]['plain']??'';
        $chosen=null; $bestDiff=999; $bestVideoIdx=0;
        $reqLive=(stripos($title,'ao vivo')!==false || stripos($title,'live')!==false);

        if($syncedList && $videos){
            $bestPair=PHP_INT_MIN;
            foreach($videos as $vi=>$v){
                $vDur=(int)($v['durationSec']??0);
                $vBase=(int)($v['karaokeScore']??50) - ($vi*4);
                foreach($syncedList as $lrc){
                    $sc=$vBase + $lrc['quality'];
                    if(!$reqLive && $lrc['isLive'])$sc-=35;
                    $diff=($vDur>30 && $lrc['durationSec']>30) ? abs($vDur-$lrc['durationSec']) : (($targetDur>30 && $lrc['durationSec']>30)?abs($targetDur-$lrc['durationSec']):8);
                    if($diff<=2)$sc+=95;
                    elseif($diff<=5)$sc+=72;
                    elseif($diff<=9)$sc+=45;
                    elseif($diff<=14)$sc+=20;
                    elseif($diff>20)$sc-=75;
                    if($sc>$bestPair){$bestPair=$sc;$chosen=$lrc;$bestVideoIdx=$vi;$bestDiff=$diff;}
                }
            }
            if($bestVideoIdx>0 && isset($videos[$bestVideoIdx])){
                $win=$videos[$bestVideoIdx];
                array_splice($videos,$bestVideoIdx,1);
                array_unshift($videos,$win);
            }
        }elseif($syncedList){
            $chosen=$syncedList[0];
            $bestDiff=0;
        }

        return [
            'syncedLyrics'=>$chosen['synced']??'',
            'plainLyrics'=>$chosen && $chosen['plain']!=='' ? $chosen['plain'] : $bestPlain,
            'lrcDurationSec'=>$chosen['durationSec']??0,
            'syncTrusted'=>($bestDiff<=18 && !empty($chosen['synced'])),
            'videos'=>$videos
        ];
    });
}

function publicVideos(string $query): array {
    $url='https://www.youtube.com/results?hl=pt&gl=BR&search_query='.rawurlencode($query);
    $ch=curl_init($url);
    $html='';
    curl_setopt_array($ch,[
        CURLOPT_USERAGENT=>'Mozilla/5.0', CURLOPT_ENCODING=>'', CURLOPT_TIMEOUT=>12, CURLOPT_CONNECTTIMEOUT=>4,
        CURLOPT_WRITEFUNCTION=>static function($ch,$chunk)use(&$html){
            if(strlen($html)+strlen($chunk)>5000000)return 0;
            $html.=$chunk;return strlen($chunk);
        }
    ]);
    $ok=curl_exec($ch);
    if(!$ok || curl_getinfo($ch,CURLINFO_RESPONSE_CODE)!==200)reject(502,'O catálogo do YouTube está indisponível.');
    if(!preg_match('~var ytInitialData\s*=\s*(\{.*?\});\s*</script>~s',$html,$match))
        reject(502,'O YouTube não forneceu a lista. Configure a chave da API no painel ou abra um link.');
    $data=json_decode($match[1],true);
    $items=[];
    $walk=static function($node)use(&$walk,&$items){
        if(!is_array($node) || count($items)>=20)return;
        if(isset($node['lockupViewModel'])){
            $v=$node['lockupViewModel'];$id=$v['contentId']??'';
            $meta=$v['metadata']['lockupMetadataViewModel']??[];
            if(preg_match('/^[a-zA-Z0-9_-]{11}$/D',$id) && isset($meta['title']['content'])){
                $items[$id]=['id'=>$id,'type'=>'youtube','title'=>$meta['title']['content'],
                    'artist'=>$meta['metadata']['contentMetadataViewModel']['metadataRows'][0]['metadataParts'][0]['text']['content']??'',
                    'image'=>'https://i.ytimg.com/vi/'.$id.'/mqdefault.jpg'];
            }
            return;
        }
        if(isset($node['videoRenderer'])){
            $video=$node['videoRenderer'];$id=$video['videoId']??'';
            if(!preg_match('/^[a-zA-Z0-9_-]{11}$/D',$id))return;
            $items[$id]=['id'=>$id,'type'=>'youtube','title'=>$video['title']['runs'][0]['text']??'YouTube',
                'artist'=>$video['longBylineText']['runs'][0]['text']??'','duration'=>$video['lengthText']['simpleText']??'',
                'image'=>'https://i.ytimg.com/vi/'.$id.'/mqdefault.jpg'];
            return;
        }
        foreach($node as $child)if(is_array($child))$walk($child);
    };
    $walk($data['contents']??[]);
    if(!$items && empty($data['contents']))reject(502,'Catálogo indisponível. Tente novamente ou use um link.');
    return array_values($items);
}
