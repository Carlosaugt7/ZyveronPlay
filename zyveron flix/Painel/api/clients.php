<?php
declare(strict_types=1);
namespace MaxTv;

// One entry per authenticated installation session. Its public ID cannot log in.
function clientTable(\PDO $db): void {
    $db->exec("CREATE TABLE IF NOT EXISTS clients (
        id TEXT PRIMARY KEY, owner TEXT UNIQUE NOT NULL, device TEXT NOT NULL,
        label TEXT NOT NULL DEFAULT '', username TEXT NOT NULL, server TEXT NOT NULL,
        seen INTEGER NOT NULL, deadline INTEGER NOT NULL, revision INTEGER NOT NULL DEFAULT 1,
        pending TEXT NOT NULL DEFAULT '')");
    $db->exec('CREATE INDEX IF NOT EXISTS clients_deadline ON clients(deadline)');
    if (random_int(0,63)===0) $db->prepare('DELETE FROM clients WHERE deadline<=?')->execute([time()]);
}
function clientRow(\PDO $db,string $id): ?array {
    $q=$db->prepare('SELECT * FROM clients WHERE id=? AND deadline>?');
    $q->execute([$id,time()]);
    return $q->fetch(\PDO::FETCH_ASSOC)?:null;
}
function clientKey(): string {
    $file=dirname(session_save_path()).'/client-updates.key';
    $h=fopen($file,'c+b');
    if (!$h || !flock($h,LOCK_EX)) reject(503,'Não foi possível abrir a chave privada.');
    try {
        $key=stream_get_contents($h);
        if ($key==='') { $key=random_bytes(32); if (fwrite($h,$key)!==32) reject(503,'Falha ao guardar a chave.');fflush($h); }
        if (strlen($key)!==32) reject(503,'Chave privada inválida.');
        return $key;
    } finally {flock($h,LOCK_UN);fclose($h);}
}
function clientSeal(array $account,string $context): string {
    $iv=random_bytes(12);
    $data=openssl_encrypt(json_encode($account,JSON_THROW_ON_ERROR),'aes-256-gcm',clientKey(),OPENSSL_RAW_DATA,$iv,$tag,$context);
    if ($data===false) reject(503,'Não foi possível proteger a alteração.');
    return base64_encode($iv.$tag.$data);
}
function clientOpen(string $value,string $context): array {
    $v=base64_decode($value,true);
    $json=openssl_decrypt(substr($v,28),'aes-256-gcm',clientKey(),OPENSSL_RAW_DATA,substr($v,0,12),substr($v,12,16),$context);
    if (!$json) reject(503,'Não foi possível aplicar a alteração.');
    return json_decode($json,true,64,JSON_THROW_ON_ERROR);
}
function clientRevoke(\PDO $db,string $owner): void {
    relayTable($db);
    $db->prepare('DELETE FROM media_tickets WHERE owner=?')->execute([$owner]);
    if ($db->query("SELECT 1 FROM sqlite_master WHERE type='table' AND name='pairing'")->fetchColumn()) {
        foreach ($db->query("SELECT code,grant_data FROM pairing WHERE grant_data IS NOT NULL")->fetchAll(\PDO::FETCH_ASSOC) as $p)
            if (hash_equals($owner,hash('sha256',(string)$p['grant_data'])))
                $db->prepare('DELETE FROM pairing WHERE code=?')->execute([$p['code']]);
    }
}
function clientForget(\PDO $db): void {
    $owner=hash('sha256',session_id());
    $db->prepare('DELETE FROM clients WHERE owner=?')->execute([$owner]);
    clientRevoke($db,$owner);
    unset($_SESSION['client'],$_SESSION['revision'],$_SESSION['account'],$_SESSION['pairSecret']);
}
function clientRegister(\PDO $db): void {
    $a=$_SESSION['account'];$id=bin2hex(random_bytes(12));
    $db->prepare('INSERT INTO clients(id,owner,device,username,server,seen,deadline) VALUES(?,?,?,?,?,?,?)')
        ->execute([$id,hash('sha256',session_id()),$_SESSION['deviceId'],$a['username'],$a['server']['id'],time(),$a['deadline']]);
    $_SESSION['client']=$id;$_SESSION['revision']=1;
}
function clientSync(\PDO $db): void {
    if (empty($_SESSION['account'])) return;
    if (empty($_SESSION['client'])) {clientRegister($db);return;}
    $id=$_SESSION['client'];$r=clientRow($db,$id);
    if (!$r || !hash_equals($r['owner'],hash('sha256',session_id()))) {clientForget($db);return;}
    if ((int)$r['revision']!==(int)$_SESSION['revision']) {
        if (!$r['pending']) {clientForget($db);return;}
        $a=clientOpen($r['pending'],$id.'|'.$r['revision']);
        $a['deadline']=(int)$r['deadline'];
        $_SESSION['account']=$a;$_SESSION['revision']=(int)$r['revision'];
        // Clear the encrypted update on the next request, after PHP persisted the session.
    } elseif ($r['pending']) {
        $db->prepare("UPDATE clients SET pending='' WHERE id=? AND revision=?")->execute([$id,$r['revision']]);
    }
    if (time()-(int)$r['seen']>=8) $db->prepare('UPDATE clients SET seen=? WHERE id=?')->execute([time(),$id]);
}
function clientValidate(\PDO $db,array $cfg,array $in): array {
    $before=$_SESSION;
    try {
        $_SESSION=['deviceId'=>'validation','csrf'=>''];
        $portal=new Portal($cfg,$db,static function($url,$post=null,$bearer='',$max=262144,$sink=null)use($cfg){
            return httpJson($url,$post,$bearer,$max,$cfg['http_metadata_origins']??[],$cfg['metadata_redirects']??[],0,$sink);
        });
        $portal->dispatch(['action'=>'login','serverId'=>$in['server'],'username'=>$in['username'],'password'=>$in['password']]);
        $a=$_SESSION['account'];
        if ($a['server']['id']!==(string)$in['server']) reject(422,'Selecione um servidor ativo.');
        return $a;
    } finally {$_SESSION=$before;}
}
function clientEdit(\PDO $db,array $cfg,array $in): void {
    $id=field($in,'client',32);$r=clientRow($db,$id);
    if (!$r || (string)$r['revision']!==field($in,'revision',12)) reject(409,'O acesso mudou. Atualize a lista de clientes.');
    $remove=$in['action']==='client_remove';
    $label=trim(field($in,'label',100));
    $change=!$remove && (field($in,'password',256)!=='' || trim(field($in,'username',128))!==$r['username'] || field($in,'server',64)!==$r['server']);
    if ($change) {
        if (empty($in['server']) || ($in['password']??'')==='') reject(422,'Para trocar o acesso, selecione o DNS e informe a senha do provedor.');
        $a=clientValidate($db,$cfg,$in);
        // Refresh the catalogue even when the provider changed only the subscription.
        $a['catalogKey']=hash('sha256',$a['key'].'|'.bin2hex(random_bytes(12)));
        $pending=clientSeal($a,$id.'|'.((int)$r['revision']+1));
    }
    $db->exec('BEGIN IMMEDIATE');
    try {
        if ($remove) {$sql='DELETE FROM clients';$values=[];}
        elseif ($change) {$sql='UPDATE clients SET label=?,username=?,server=?,pending=?,revision=revision+1';$values=[$label,$a['username'],$a['server']['id'],$pending];}
        else {$sql='UPDATE clients SET label=?';$values=[$label];}
        $q=$db->prepare($sql.' WHERE id=? AND revision=? AND deadline>?');
        $q->execute(array_merge($values,[$id,$r['revision'],time()]));
        if ($q->rowCount()!==1) reject(409,'A lista mudou. Atualize a página.');
        if ($remove || $change) clientRevoke($db,$r['owner']);
        $db->exec('COMMIT');
    } catch (\Throwable $e) {$db->exec('ROLLBACK');throw $e;}
}
