<?php
declare(strict_types=1);
namespace MaxTv;

function installation(\PDO $db): array {
    $db->exec('CREATE TABLE IF NOT EXISTS installation (id INTEGER PRIMARY KEY CHECK(id=1), config TEXT NOT NULL)');
    $read = static function() use ($db) {
        return $db->query('SELECT config FROM installation WHERE id=1')->fetchColumn();
    };
    $value = $read();
    if ($value === false) {
        $defaults = ['servers'=>[], 'branding'=>['name'=>'Zyveron Flix','icon'=>'','logo'=>'','login_background'=>'','home_background'=>''],
            'next_id'=>1, 'preferred'=>0, 'password'=>'', 'namespace'=>'https://flix.loja-am.top'];
        $db->prepare('INSERT OR IGNORE INTO installation(id,config) VALUES(1,?)')->execute([json_encode($defaults,JSON_THROW_ON_ERROR)]);
        $value = $read();
    }
    return json_decode($value,true,32,JSON_THROW_ON_ERROR);
}

// Initialize admin credentials only when this installation has no password.
// Existing passwords and all other installation settings are preserved.
function adminInstallation(\PDO $db): array {
    $tenant = installation($db);
    if ($tenant['password'] !== '') return $tenant;
    $db->exec('BEGIN IMMEDIATE');
    try {
        // Re-read under the write lock so concurrent requests cannot reset a password.
        $tenant = installation($db);
        if ($tenant['password'] === '') {
            $envPass = getenv('ZYVERON_ADMIN_PASSWORD');
            $tenant['password'] = ($envPass && strlen($envPass) >= 8)
                ? password_hash($envPass, PASSWORD_DEFAULT)
                : '$2a$12$Smk0LUVt9YEzIi0Y1e2nwOXTrRu247pZ4ipUfolWv0VeF12P4R9OS';
            $db->prepare('UPDATE installation SET config=? WHERE id=1')->execute([json_encode($tenant,JSON_THROW_ON_ERROR)]);
        }
        $db->exec('COMMIT');
    } catch (\Throwable $e) {
        $db->exec('ROLLBACK');
        throw $e;
    }
    return $tenant;
}

function displayImage(string $value): string {
    if(!preg_match('/^upload:([a-f0-9]{64})$/D',$value,$m))return $value;
    $host=$_SERVER['HTTP_HOST']??'';
    if(!preg_match('/^[a-z0-9.-]+(:[0-9]+)?$/iD',$host))return '';
    $https = (!empty($_SERVER['HTTPS']) && $_SERVER['HTTPS'] !== 'off') || (int)($_SERVER['SERVER_PORT'] ?? 0) === 443 || strtolower((string)($_SERVER['HTTP_X_FORWARDED_PROTO'] ?? '')) === 'https';
    $scheme = $https ? 'https' : 'http';
    return $scheme.'://'.$host.rtrim(str_replace('\\','/',dirname(dirname($_SERVER['SCRIPT_NAME']))),'/').'/api/image.php?id='.$m[1];
}

function publicBrand(array $tenant): array {
    $brand=$tenant['branding'];
    foreach(['icon','logo','login_background','home_background'] as $key)$brand[$key]=displayImage($brand[$key]??'');
    return $brand;
}

function installationSettings(array $cfg, \PDO $db): array {
    if(empty($cfg['local_panel'])) return $cfg;
    $tenant = installation($db);
    $servers = array_values(array_filter($tenant['servers'],static function($s){return $s['enabled'];}));
    $providers=require __DIR__.'/providers.php';
    $tenant['branding']=publicBrand($tenant);
    $cfg['tenant_config'] = ['servers'=>$servers,'branding'=>['app_name'=>$tenant['branding']['name']]+$tenant['branding']];
    $cfg['services']=['youtube'=>$tenant['youtube']??true,'music'=>$tenant['music']??true];
    $cfg['youtube_key']=$tenant['youtube_key']??'';
    $cfg['preferred_server_id'] = $tenant['preferred'];
    $cfg['account_namespace'] = $tenant['namespace'];
    foreach($servers as $server){
        foreach($providers[$server['url']]??[] as $key=>$rules)$cfg[$key]=array_merge($cfg[$key]??[],$rules);
        $port=parse_url($server['url'],PHP_URL_PORT);
        if($port)$cfg['relay_ports']=array_unique(array_merge($cfg['relay_ports']??[80,443],[$port]));
        $cfg['relay_hosts'][] = strtolower((string)parse_url($server['url'],PHP_URL_HOST));
        if (!empty($server['retry_http']) && strpos($server['url'],'http://')===0) {
            $cfg['http_metadata_origins']['retry:'.$server['id']]=$server['url'];
        }
        if ($server['http'] && strpos($server['url'],'http://')===0) $cfg['http_metadata_origins'][$server['id']]=$server['url'];
    }
    require_once __DIR__.'/zyveron.php';
    return zyveronApplyServers($cfg, $db);
}
