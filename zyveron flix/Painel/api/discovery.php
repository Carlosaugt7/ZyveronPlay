<?php
declare(strict_types=1);
namespace MaxTv;

function discover(array $in,array $cfg,\PDO $db): array {
    $kind=field($in,'service',12);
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
