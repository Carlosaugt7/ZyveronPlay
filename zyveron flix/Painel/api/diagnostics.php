<?php
declare(strict_types=1);
namespace MaxTv;

// Only structured fields are accepted. Never persist raw requests, headers, URLs or exception messages.
function diagDb(): \PDO {
    static $db;
    if ($db) return $db;
    $dir=dirname(session_save_path());
    if (!$dir || $dir==='.') throw new \RuntimeException('Private directory unavailable');
    $db=new \PDO('sqlite:'.$dir.'/playback-reports.sqlite',null,null,[\PDO::ATTR_ERRMODE=>\PDO::ERRMODE_EXCEPTION]);
    $db->exec('PRAGMA busy_timeout=250; PRAGMA foreign_keys=ON;
        CREATE TABLE IF NOT EXISTS reports(id TEXT PRIMARY KEY,created INTEGER,owner TEXT,kind TEXT,item TEXT,server INTEGER,device TEXT,state TEXT,seq INTEGER);
        CREATE TABLE IF NOT EXISTS routes(ticket TEXT PRIMARY KEY,id TEXT REFERENCES reports(id) ON DELETE CASCADE,format TEXT);
        CREATE TABLE IF NOT EXISTS events(n INTEGER PRIMARY KEY,id TEXT REFERENCES reports(id) ON DELETE CASCADE,at INTEGER,detail TEXT);
        CREATE INDEX IF NOT EXISTS event_report ON events(id,n)');
    return $db;
}
function diagPrune(\PDO $db): void {
    $db->exec('DELETE FROM reports WHERE created<'.(time()-259200).' OR id IN (SELECT id FROM reports ORDER BY created DESC LIMIT -1 OFFSET 400)');
}
// The confirmation applies to the list the administrator saw, including when
// another device starts a new report while the confirmation is open.
function diagClear(array $ids): int {
    if (!$ids || count($ids)>400) throw new \InvalidArgumentException('Atualize a lista e tente novamente.');
    foreach ($ids as $id) {
        if (!is_string($id) || !preg_match('/^[A-F0-9]{10}$/D',$id))
            throw new \InvalidArgumentException('Lista de registros inválida.');
    }
    $placeholders=implode(',',array_fill(0,count($ids),'?'));
    $query=diagDb()->prepare("DELETE FROM reports WHERE id IN ($placeholders)");
    $query->execute(array_values($ids));
    return $query->rowCount();
}
function diagTime(int $ts): string {
    return (new \DateTimeImmutable('@'.$ts))->setTimezone(new \DateTimeZone('America/Sao_Paulo'))->format('d/m/Y H:i:s');
}
function diagFormat($s): string {
    return in_array($s,['MP4','MKV','HLS','WEBM','AVI','MPEG-TS','Compatível','Direto','MOV','M4V','MSE'],true)?$s:'outro';
}
function diagEvent(string $id,string $detail): void {
    $db=diagDb();
    $db->prepare('INSERT INTO events(id,at,detail) VALUES(?,?,?)')->execute([$id,time(),$detail]);
    $db->prepare('DELETE FROM events WHERE id=? AND n NOT IN (SELECT n FROM events WHERE id=? ORDER BY n LIMIT 120) AND n NOT IN (SELECT n FROM events WHERE id=? ORDER BY n DESC LIMIT 80)')->execute([$id,$id,$id]);
}
function diagBegin(array $in,array $data): string {
    $db=diagDb();diagPrune($db);
    $id=strtoupper(bin2hex(random_bytes(5)));
    $ua=$_SERVER['HTTP_USER_AGENT']??'';
    $device=preg_match('/web[0o]s|netcast/i',$ua)?'LG webOS':(stripos($ua,'Tizen')!==false?'Samsung Tizen':(stripos($ua,'Android')!==false?'Android':'Navegador'));
    if(preg_match('~(?:Chrome|Chromium)/([0-9]{1,3})~',$ua,$m))$device.=' · Chromium '.$m[1];
    $kind=['movie'=>'Filme','episode'=>'Episódio','live'=>'Canal'][$in['kind']??'']??'Vídeo';
    $db->prepare('INSERT INTO reports VALUES(?,?,?,?,?,?,?,?,0)')->execute([$id,time(),hash('sha256',session_id()),$kind,identifier($in['id']??''),(int)($_SESSION['account']['server']['id']??0),$device,'Solicitado']);
    foreach(array_merge([$data],$data['alternatives']??[]) as $s){
        if(preg_match('~/relay\.php\?t=([a-f0-9]{64})(?:&|$)~',$s['url']??'',$m))
            $db->prepare('INSERT OR IGNORE INTO routes VALUES(?,?,?)')->execute([hash('sha256',$m[1]),$id,diagFormat($s['quality']??'')]);
    }
    return $id;
}
function diagClient(array $in): void {
    $id=field($in,'report',10);$event=field($in,'event',15);
    $states=['open'=>'Abrindo','error'=>'Tentativa falhou','timeout'=>'Tempo esgotado','playing'=>'Iniciou','progress'=>'Reproduziu','failed'=>'Falhou','metadata'=>'Metadados','stalled'=>'Travou','stage'=>'Etapa do player','ended'=>'Finalizou','closed'=>'Player fechado'];
    if(!isset($states[$event]) || !preg_match('/^[A-F0-9]{10}$/D',$id))return;
    $db=diagDb();$q=$db->prepare('SELECT owner FROM reports WHERE id=? AND created>?');$q->execute([$id,time()-259200]);
    $owner=$q->fetchColumn();$q->closeCursor();
    if(!$owner || !hash_equals($owner,hash('sha256',session_id())))return;
    $num=static function($k)use($in){return max(0,min(99999999,(int)($in[$k]??0)));};
    $why=$in['why']??'';
    if(!in_array($why,['network','decode','unsupported','timeout','aborted','hls','seek','autoplay','mse','stall','none','index','indexed','codec','range','buffer','early-end'],true))$why='none';
    $detail='TV #'.$num('seq').' · '.$states[$event].' · tentativa '.$num('attempt').' · '.diagFormat($in['format']??'').' · '.$num('ms').' ms · posição '.$num('pos').' s · '.$num('width').'x'.$num('height').' · erro de mídia '.$num('media').' · duração '.$num('duration').' s · rede '.$num('network').' · pronto '.$num('ready').' · '.$why;
    diagEvent($id,$detail);
    if(!in_array($event,['metadata','stage'],true))$db->prepare('UPDATE reports SET state=?,seq=? WHERE id=? AND seq<?')->execute([$states[$event],$num('seq'),$id,$num('seq')]);
}
function diagRoute(string $ticket): ?array {
    try {
        $q=diagDb()->prepare('SELECT id,format FROM routes WHERE ticket=?');
        $q->execute([hash('sha256',$ticket)]);return $q->fetch(\PDO::FETCH_ASSOC)?:null;
    }catch(\Throwable $ignored){return null;}
}
function diagTransport(?array $route,string $method,string $range,string $stage,int $status,int $errno,int $ms,int $bytes,string $contentRange): void {
    if(!$route)return;
    try {
        $db=diagDb();
        if($status>=200 && $status<300){
            $q=$db->prepare('SELECT COUNT(*) FROM events WHERE id=? AND detail LIKE ?');$q->execute([$route['id'],'Servidor · '.$route['format'].'% HTTP 2%']);
            $count=$q->fetchColumn();$q->closeCursor();if($count>=10)return;
        }
        $r=preg_match('/^bytes=[0-9]*-[0-9]*$/D',$range)?$range:'sem faixa';
        $cr=preg_match('~^bytes [0-9]+-[0-9]+/[0-9]+$~D',$contentRange)?$contentRange:'—';
        diagEvent($route['id'],'Servidor · '.$route['format'].' · '.$stage.' · '.$method.' '.$r.' · HTTP '.$status.' · cURL '.$errno.' · '.$ms.' ms · recebidos '.$bytes.' bytes · '.$cr);
    }catch(\Throwable $ignored){}
}
function diagRows(string $id=''): array {
    $db=diagDb();diagPrune($db);
    $s=$db->prepare('SELECT id,created,kind,item,server,device,state FROM reports '.($id!==''?'WHERE id=? ':'').'ORDER BY created DESC LIMIT 400');
    $s->execute($id!==''?[$id]:[]);return $s->fetchAll(\PDO::FETCH_ASSOC);
}
function diagText(array $row): string {
    $text="Zyveron Flix · diagnóstico de reprodução\nHorário de Brasília · ".diagTime((int)$row['created'])."\nCódigo ".$row['id']." · ".$row['state']."\n".$row['device']." · ".$row['kind']." #".$row['item']." · servidor #".$row['server']."\n\n";
    $q=diagDb()->prepare('SELECT at,detail FROM events WHERE id=? ORDER BY n');$q->execute([$row['id']]);
    foreach($q as $e)$text.=diagTime((int)$e['at']).'  '.$e['detail']."\n";
    return $text."\nMSE indica montagem do MP4 pelo WebPlayer. indexed indica leitura do índice, codec indica formato recusado, range indica falha na leitura de uma parte do arquivo.\nErro de mídia da TV: 0 sem código, 1 cancelamento, 2 rede, 3 decodificação, 4 fonte não aceita.\nHTTP 206 indica resposta parcial. Redirecionamentos são normais. cURL 23 também pode indicar que o aparelho mudou de faixa ou fechou o vídeo.\nVerificar na hospedagem os limites de resposta, tempo e entrega de intervalos no horário indicado. O código M4 do app sozinho não identifica a causa.\n";
}

