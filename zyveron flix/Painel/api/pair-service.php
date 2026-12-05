<?php
declare(strict_types=1);
namespace MaxTv;

function pairRequest(array $in, array $cfg, \PDO $db, Portal $portal): array {
    if ($cfg['mode'] !== 'desktop') reject(409, 'Este painel exige ativação do próprio dispositivo.');
    $db->exec('CREATE TABLE IF NOT EXISTS pairing (code TEXT PRIMARY KEY, device TEXT NOT NULL UNIQUE, verifier TEXT NOT NULL, expires INTEGER NOT NULL, grant_data TEXT)');
    $db->prepare('DELETE FROM pairing WHERE expires<=?')->execute([time()]);
    $action = field($in,'action',12);
    $device = $_SESSION['deviceId'];
    if ($action === 'start') {
        if (!empty($_SESSION['account'])) reject(409,'A TV já está conectada.');
        rate($db,'pair-start:'.$device,8,300);
        $code = strtoupper(bin2hex(random_bytes(4)));
        $secret = bin2hex(random_bytes(32));
        // A TV guarda a chave real na sessão. O telefone só recebe o código de uso único.
        $_SESSION['pairSecret'] = $secret;
        $db->prepare('INSERT OR REPLACE INTO pairing(code,device,verifier,expires) VALUES(?,?,?,?)')
           ->execute([$code,$device,hash('sha256',$secret),time()+300]);
        return ['code'=>$code,'pollingSecret'=>$secret,'expiresIn'=>300];
    }
    $code = strtoupper(field($in,'code',8));
    if (!preg_match('/^[0-9A-F]{8}$/D',$code)) reject(422,'Digite os 8 caracteres que aparecem na TV.');
    if ($action === 'approve') {
        rate($db,'pair-approve:'.($_SERVER['REMOTE_ADDR'] ?? ''),10,300);
        $portal->dispatch(['action'=>'check']);
        // O identificador refere-se à sessão privada já existente no aparelho que aprova.
        // Nenhuma senha de assinante é copiada para a tabela de pareamento.
        $q=$db->prepare('UPDATE pairing SET grant_data=? WHERE code=? AND expires>? AND grant_data IS NULL AND device<>?');
        $q->execute([session_id(),$code,time(),$device]);
        if ($q->rowCount()!==1) reject(410,'Código expirado ou já utilizado.');
        return ['approved'=>true];
    }
    if ($action!=='poll') reject(422,'Operação de ativação inválida.');
    $secret=field($in,'pollingSecret',64);
    if (!isset($_SESSION['pairSecret']) || !hash_equals($_SESSION['pairSecret'],$secret)) reject(403,'Solicitação de ativação inválida.');
    $q=$db->prepare('SELECT grant_data FROM pairing WHERE code=? AND device=? AND verifier=? AND expires>?');
    $q->execute([$code,$device,hash('sha256',$secret),time()]);
    $grant=$q->fetch(\PDO::FETCH_ASSOC);
    $q->closeCursor();
    if (!$grant) reject(410,'Código expirado. Gere outro código na TV.');
    if (!$grant['grant_data']) return ['active'=>false];
    // Emprega o próprio módulo de sessões do PHP para ler a conta autorizada.
    $phone=$grant['grant_data'];
    $tv=session_id();
    session_write_close();
    session_id($phone);
    if (!session_start(['use_cookies'=>0,'read_and_close'=>true])) reject(410,'A sessão do telefone encerrou.');
    $account=$_SESSION['account'] ?? null;
    session_id($tv);
    if (!session_start(['use_cookies'=>1])) reject(410,'Reabra a sessão da TV.');
    if (!$account || $account['deadline']<=time() || ($account['expiry'] && $account['expiry']<=time())) reject(410,'Entre novamente no telefone.');
    // Keep the grant and TV session intact until the provider finishes validating the account.
    $_SESSION['account']=$account;
    try {
        $portal->dispatch(['action'=>'check']);
        $q=$db->prepare('DELETE FROM pairing WHERE code=? AND device=? AND grant_data=? AND expires>?');
        $q->execute([$code,$device,$phone,time()]);
        if ($q->rowCount()!==1) reject(410,'Código expirado ou já utilizado.');
    } catch (\Throwable $e) {
        unset($_SESSION['account']);
        throw $e;
    }
    unset($_SESSION['pairSecret']);
    session_regenerate_id(true);
    $_SESSION['csrf']=bin2hex(random_bytes(24));
    return ['active'=>true];
}
