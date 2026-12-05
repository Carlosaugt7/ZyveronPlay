<?php
declare(strict_types=1);
namespace MaxTv;
require_once __DIR__.'/tv-branding.php';

final class Portal {
    private $cfg;
    private $db;
    private $fetch;
    public function __construct(array $cfg, \PDO $db, callable $fetch) {
        $this->cfg = $cfg;
        $this->db = $db;
        $this->fetch = $fetch;
        safeBase($cfg['panel_base']);
        if (!in_array($cfg['mode'], ['desktop','myplayer'], true)) reject(503, 'Modo do painel inválido.');
    }
    private function panel(string $path, ?array $body = null, string $token = ''): array {
        $raw = ($this->fetch)(rtrim($this->cfg['panel_base'],'/').'/api/'.$path, $body, $token);
        if ($this->cfg['mode'] === 'desktop') {
            if (empty($raw['ok'])) reject(502, 'Configuração do painel indisponível.');
            return $raw;
        }
        if (empty($raw['success']) || !is_array($raw['data'] ?? null)) reject(403, 'Acesso indisponível no painel da revenda.');
        return $raw['data'];
    }
    private function code(array $input): string {
        $code = field($input,'code',64, $_SESSION['account']['code'] ?? '');
        $fixed = trim($this->cfg['reseller_code'] ?? '');
        if ($this->cfg['mode'] === 'desktop') return '';
        if ($fixed !== '' && $code !== '' && $code !== $fixed) reject(403, 'Esta instalação pertence a outra revenda.');
        $code = $fixed ?: $code;
        if (!preg_match('/^[a-zA-Z0-9_-]{0,64}$/D',$code)) reject(422,'Código de revenda inválido.');
        return $code;
    }
    private function normalize(array $r, string $code): array {
        $my = $this->cfg['mode'] === 'myplayer';
        $base = rtrim($this->cfg['panel_base'],'/');
        if (!is_array($r['servers'] ?? null)) reject(502,'Configuração incompleta no painel.');
        $b = $r['branding'] ?? []; $support = $r['support'] ?? [];
        if ($my) {
            $owner = $r['reseller'] ?? null;
            if (!isset($r['server_time'],$r['config'],$r['support']) || $r['server_time'] <= 0 || !array_key_exists('reseller',$r)) reject(502,'Resposta inválida da revenda.');
            if ($code === '' ? $owner !== null : (!is_array($owner) || ($owner['code'] ?? null) !== $code || ($owner['status'] ?? '') !== 'ACTIVE' || (!empty($owner['expires_at']) && $owner['expires_at'] <= $r['server_time']))) reject(403, 'Revenda vencida ou bloqueada.');
            $b = ['app_name'=>'My.Player','accent'=>'#00c69a','logo'=>$r['config']['logo'] ?? '', 'login_background'=>$r['config']['background'] ?? '', 'home_background'=>$r['config']['background'] ?? ''];
            $support = ['whatsapp'=>$support['support_whatsapp'] ?? '', 'site'=>$support['support_link'] ?? ''];
        }
        $accent = text($b['accent'] ?? '');
        $servers = [];
        $rawServers = $r['servers'];
        foreach ($rawServers as $row) {
            if (!is_array($row) || ($my && (int)($row['active'] ?? 0) !== 1)) continue;
            $id = text($row['id'] ?? ''); $original = rtrim(text($row['url'] ?? $row['host'] ?? ''),'/');
            if (!$id || !preg_match('~^https?://~i',$original)) continue;
            $origin = $this->cfg['https_origins'][$id] ?? preg_replace('~^http://~i','https://',$original);
            $origin = safeBase($origin);
            $api = ($this->cfg['http_metadata_origins'][$id] ?? '') === $original ? $original : $origin;
            $servers[$id] = ['id'=>$id,'name'=>text($row['name'] ?? 'Servidor'),'origin'=>$origin,'api'=>$api,'original'=>$original,'priority'=>(int)($row['priority'] ?? count($servers))];
        }
        uasort($servers, static function($a,$b){ return $a['priority'] <=> $b['priority']; });
        return [
            'owner'=>(int)($r['reseller']['id'] ?? 0), 'servers'=>$servers, 'maintenance'=>!empty($r['maintenance']), 'message'=>text($r['message'] ?? ''),
            'branding'=>['appName'=>text($b['app_name'] ?? 'MAX WebPlayer'), 'logo'=>mediaImage($b['logo'] ?? '',$base),
                'loginBackground'=>mediaImage($b['login_background'] ?? '',$base), 'homeBackground'=>mediaImage($b['home_background'] ?? '',$base),
                'accent'=>preg_match('/^#[0-9a-f]{6}$/iD',$accent) ? $accent : '#ef171f',
                'support'=>['whatsapp'=>preg_replace('/\D+/','',text($support['whatsapp'] ?? '')),'site'=>mediaImage($support['site'] ?? ''),'telegram'=>text($support['telegram'] ?? '')]]
        ];
    }
    private function config(string $code, bool $fresh = false): array {
        if (isset($this->cfg['tenant_config'])) return $this->normalize($this->cfg['tenant_config'],$code);
        $load = function() use($code) {
            $data = $this->cfg['mode'] === 'desktop' ? $this->panel('desktop/v1/config.php') : $this->panel('app-config.php',['reseller_code'=>$code]);
            if ($this->cfg['mode'] === 'desktop') {
                $tv = tvBranding($this->cfg,$this->db,$this->fetch);
                foreach (['name'=>'app_name','logo'=>'logo','login_background'=>'login_background','home_background'=>'home_background'] as $from=>$to) {
                    if (isset($tv[$from])) $data['branding'][$to]=$tv[$from];
                }
            }
            return $this->normalize($data,$code);
        };
        if ($fresh) return $load();
        return cached($this->db,'config:'.hash('sha256',serialize($this->cfg)).':'.$code,30,$load);
    }
    private function xt(array $a, string $action = '', array $params = [], ?callable $sink = null): array {
        $q = ['username'=>$a['username'],'password'=>$a['password']];
        if ($action) $q['action'] = $action;
        $url = $a['server']['api'].'/player_api.php?'.http_build_query($q+$params,'','&',PHP_QUERY_RFC3986);
        $max=$sink!==null ? 192*1024*1024 : ($action ? 8*1024*1024 : 131072);
        return ($this->fetch)($url,null,'',$max,$sink);
    }
    private function accountInfo(array $a): array {
        try { $raw=$this->xt($a); }
        catch (Failure $e) {
            if ($e->getCode()!==502) throw $e;
            $raw=$this->xt($a);
        }
        $info = $raw['user_info'] ?? [];
        $expiry = (int)($info['exp_date'] ?? 0);
        if ((int)($info['auth'] ?? 0) !== 1 || strtolower(text($info['status'] ?? '')) !== 'active' || ($expiry && $expiry <= time())) reject(403,'Usuário ou senha inválidos, acesso vencido ou bloqueado.');
        return [$info, $raw['server_info'] ?? []];
    }
    private function publicUser(array $a, array $info): array {
        return ['username'=>$a['username'],'status'=>text($info['status']),'expiresAt'=>empty($info['exp_date']) ? '' : gmdate('c',(int)$info['exp_date']),'maxConnections'=>(int)($info['max_connections'] ?? 0),'activeConnections'=>(int)($info['active_cons'] ?? 0)];
    }
    private function verifyDevice(array $a, ?array $info = null): array {
        $server = $a['server']; $token = $_SESSION['deviceToken'];
        if ($info === null) {
            $data = $this->panel('server_config.php?version=0',null,$token);
            if (empty($data['active'])) reject(403,'Dispositivo desativado pelo painel.');
        } else {
            $data = $this->panel('device.php',['device_id'=>$_SESSION['deviceId'],'interactive_login'=>true,'registration_token'=>$token,
                'credential_proof'=>hash('sha256', "myplayer-binding-v1\0".$server['id']."\0".$a['username']."\0".$a['password']),
                'reseller_code'=>$a['code'],'username'=>$a['username'],'server'=>$server['original'],'server_id'=>(int)$server['id'],
                'model'=>'Media Station X / Navegador','app_version'=>'1.0.0','status'=>$info['status'],'expiration'=>$info['exp_date'] ?? ''],$token);
        }
        $config = $this->normalize($data['configuration'] ?? [],$a['code']);
        $auth = $data['authorization'] ?? [];
        if ((int)($auth['client_id'] ?? 0) <= 0 || !isset($auth['owner_id']) || (int)$auth['owner_id'] !== $config['owner'] || text($auth['server_id'] ?? '') !== $server['id'] || ($auth['username'] ?? null) !== $a['username']) reject(403,'Vínculo do dispositivo ou da revenda inválido.');
        if (!empty($data['token']) && is_string($data['token'])) $_SESSION['deviceToken'] = $data['token'];
        return $config;
    }
    private function status(string $code, array $config): array {
        $a = $_SESSION['account'] ?? null;
        return ['authenticated'=>$a !== null,'user'=>$a['user'] ?? null,'serverName'=>$a['server']['name'] ?? '',
            'branding'=>$config['branding'],'servers'=>array_values(array_map(static function($s){return ['id'=>$s['id'],'name'=>$s['name']];}, $config['servers'])),
            'services'=>$this->cfg['services']??[], 'preferredServerId'=>$this->preferred($config), 'deviceId'=>$_SESSION['deviceId'],'msxDeviceId'=>$_SESSION['msxDeviceId'] ?? '', 'accountKey'=>$a['key'] ?? '', 'code'=>$code,'csrf'=>$_SESSION['csrf'],
            'zyveron'=>['mac'=>$_SESSION['zyveron_mac'] ?? '', 'key'=>$_SESSION['zyveron_key'] ?? ''],
            'maintenance'=>$config['maintenance'],'message'=>$config['message'],'panelMode'=>$this->cfg['mode'],'requiresCode'=>false];
    }
    private function preferred(array $config): string {
        $id = (string)($this->cfg['preferred_server_id'] ?? '');
        $expected = $this->cfg['http_metadata_origins'][$id] ?? '';
        return $this->cfg['mode'] === 'desktop' && isset($config['servers'][$id]) && (!$expected || $config['servers'][$id]['original'] === $expected) ? $id : '';
    }
    private function verify(bool $forced): array {
        if (empty($_SESSION['account'])) reject(401,'Entre novamente.');
        $a =& $_SESSION['account'];
        if ($a['deadline'] <= time() || ($a['expiry'] && $a['expiry'] <= time())) {unset($_SESSION['account']); reject(401,'Sessão vencida. Entre novamente.');}
        if (!$forced && ($a['checked'] + 45) > time()) return $a['config'];
        try {
            $config = $this->cfg['mode'] === 'myplayer' ? $this->verifyDevice($a) : $this->config($a['code'],true);
            $s = $config['servers'][$a['server']['id']] ?? null;
            if (!$s || $s['api'] !== $a['server']['api']) reject(403,'O servidor desta conta mudou. Entre novamente.');
            if ($config['maintenance']) reject(503,'Painel em manutenção.');
            list($info) = $this->accountInfo($a);
            $a['expiry']=(int)($info['exp_date'] ?? 0); $a['user']=$this->publicUser($a,$info);
            $a['checked']=time(); $a['config']=$config;
            return $config;
        } catch (Failure $e) {
            if (in_array($e->getCode(),[401,403],true)) unset($_SESSION['account']);
            throw $e;
        }
    }
    private function login(array $in): array {
        $username=trim(field($in,'username',128)); $password=field($in,'password',256);
        $code=$this->code($in); $id=field($in,'serverId',64);
        unset($_SESSION['account']);
        if ($username === '' || $password === '') reject(422,'Informe usuário e senha.');
        $config=$this->config($code,true);
        if ($config['maintenance']) reject(503,'Painel em manutenção.');
        $servers=$config['servers'];
        if ($id === '') {
            $id=$this->preferred($config);
            if ($this->cfg['mode']==='desktop' && !empty($this->cfg['preferred_server_id']) && $id==='') reject(422,'O servidor preferido saiu do painel. Escolha um servidor para continuar.');
        }
        if ($id !== '') {
            if (!isset($servers[$id])) reject(422,'Servidor indisponível.');
            $servers=[$servers[$id]];
        }
        $network = false; $denied=false;
        foreach ($servers as $server) {
            $a=['username'=>$username,'password'=>$password,'server'=>$server,'code'=>$code];
            try { list($info,$serverInfo)=$this->accountInfo($a); }
            catch (Failure $e) { if ($e->getCode() === 429) throw $e; if ($e->getCode() === 403) $denied=true; else { $network=true; $lastNetwork=$e->getMessage(); } continue; }
            if ($this->cfg['mode'] === 'myplayer') $config=$this->verifyDevice($a,$info);
            $a['user']=$this->publicUser($a,$info);
            $a['key']=hash('sha256',implode('|',[$this->cfg['account_namespace'] ?? $this->cfg['panel_base'],$code,$server['id'],$server['api'],$username]));
            $a['expiry']=(int)($info['exp_date'] ?? 0); $a['checked']=time(); $a['config']=$config;
            $a['deadline']=time()+(!empty($in['remember']) ? 30*86400 : 43200);
            // Trust the port announcement only for this configured host. CDN changes require operator approval.
            $candidate = parse_url($server['origin']);
            if (!isset($this->cfg['https_origins'][$server['id']]) && ($serverInfo['url'] ?? '') === $candidate['host'] && !empty($serverInfo['https_port']) && ctype_digit((string)$serverInfo['https_port'])) {
                $port=(int)$serverInfo['https_port'];
                if ($port>0 && $port<=65535) $a['server']['origin']='https://'.$candidate['host'].($port === 443 ? '' : ':'.$port).($candidate['path'] ?? '');
            }
            $_SESSION['account']=$a; $_SESSION['csrf']=bin2hex(random_bytes(24));
            return $this->status($code,$config);
        }
        if ($network && !$denied) reject(502,$lastNetwork);
        reject(403,'Usuário ou senha inválidos, ou acesso indisponível.');
    }
    public function dispatch(array $in): array {
        $action=field($in,'action',24);
        if ($action === 'login') return $this->login($in);
        if ($action === 'logout') {unset($_SESSION['account']); $_SESSION['csrf']=bin2hex(random_bytes(24)); return ['csrf'=>$_SESSION['csrf']];}
        if ($action === 'boot') {
            if (isset($in['msxDeviceId']) && preg_match('/^[a-f0-9]{64}$/iD',field($in,'msxDeviceId',64))) $_SESSION['msxDeviceId']=$in['msxDeviceId'];
            $code=$this->code($in);
            if (isset($_SESSION['account']) && $code !== $_SESSION['account']['code']) reject(409,'Saia antes de trocar de revenda.');
            $config=isset($_SESSION['account']) ? $this->verify(false) : $this->config($code);
            return $this->status($code,$config);
        }
        // Reuse a recent successful local-panel validation. Expiry and remote revocation
        // are still checked on every request. External panels retain their device checks.
        $config=$this->verify($action==='check' || ($action==='playback' && empty($this->cfg['local_panel'])));
        $a=$_SESSION['account'];
        if ($action==='check') return $this->status($a['code'],$config);
        if($action==='discover'){
              if(session_status()===PHP_SESSION_ACTIVE)session_write_close();
              require_once __DIR__.'/discovery.php';
              return discover($in,$this->cfg,$this->db);
          }
          return $this->catalogAction($action,$in,$a);
    }
    private function catalogAction(string $action,array $in,array $a): array {
        $catalog=new Catalog($this->db, function($act,$params,$sink=null) use($a){return $this->xt($a,$act,$params,$sink);},$a['catalogKey']??$a['key']);
        if ($action==='playback') return playback($a,$in,$this->db,$this->cfg);
        // Catalog searches can run for several seconds. Authentication has been verified.
        if (session_status() === PHP_SESSION_ACTIVE) session_write_close();
        return $catalog->run($action,$in);
    }
}
