<?php
declare(strict_types=1);
namespace MaxTv;
require_once __DIR__.'/../api/runtime.php';
require_once __DIR__.'/../api/tenant.php';
require_once __DIR__.'/brand.php';
require_once __DIR__.'/../api/clients.php';
require_once __DIR__.'/../api/relay-lib.php';
require_once __DIR__.'/../api/portal.php';
require_once __DIR__.'/../api/catalog.php';
header('Cache-Control: private, no-store');
header('X-Frame-Options: DENY');
header('Referrer-Policy: no-referrer');
header("Content-Security-Policy: default-src 'self'; style-src 'self'; img-src 'self' https: blob:; form-action 'self'; frame-ancestors 'none'; base-uri 'none'");
$db=storage(require __DIR__.'/../api/settings.php');
$t=adminInstallation($db);
session_name('maxadmin'.substr(hash('sha256',__DIR__),0,12));
ini_set('session.use_strict_mode','1');
session_set_cookie_params(['path'=>rtrim(dirname($_SERVER['SCRIPT_NAME']),'/').'/', 'httponly'=>true,
    'secure'=>PHP_SAPI!=='cli-server', 'samesite'=>'Strict']);
session_start();
if(empty($_SESSION['token'])) $_SESSION['token']=bin2hex(random_bytes(32));
function h($s): string {return htmlspecialchars((string)$s,ENT_QUOTES|ENT_SUBSTITUTE,'UTF-8');}
function token(): void {echo '<input type="hidden" name="token" value="'.h($_SESSION['token']).'">';}
function logged(array $t): bool {
    return $t['password']!=='' && hash_equals(hash('sha256',$t['password']),$_SESSION['auth']??'');
}
function authorize(array $t): void {
    session_regenerate_id(true);
    $_SESSION=['token'=>bin2hex(random_bytes(32)),'auth'=>hash('sha256',$t['password'])];
}
function passwordInput(): string {
    $pw=(string)($_POST['new_password']??'');
    if(strlen($pw)<12 || strlen($pw)>72) throw new \InvalidArgumentException('Use uma senha de 12 a 72 bytes.');
    return password_hash($pw,PASSWORD_DEFAULT);
}
function inputUrl(string $v,bool $image): string {
    if($image && $v==='') return '';
    $u=parse_url($v);
    if(strlen($v)>2048 || !filter_var($v,FILTER_VALIDATE_URL) || !$u || empty($u['host']) ||
        !in_array($u['scheme']??'',$image?['https']:['https','http'],true) ||
        isset($u['user']) || isset($u['pass']) || isset($u['fragment']) || (!$image && isset($u['query'])))
        throw new \InvalidArgumentException($image?'Use uma URL HTTPS para a imagem.':'Confira a URL do servidor.');
    return $image?$v:rtrim($v,'/');
}
function nameInput(): string {
    $name=trim((string)($_POST['name']??''));
    if($name==='' || strlen($name)>120)throw new \InvalidArgumentException('Informe um nome de até 120 bytes.');
    return $name;
}
$error='';
if($_SERVER['REQUEST_METHOD']==='POST'){
    $transaction=false;
    try{
        if(!hash_equals($_SESSION['token'],(string)($_POST['token']??''))) throw new \InvalidArgumentException('Formulário expirado. Atualize a página.');
        $action=(string)($_POST['action']??'');
        if($action==='login')rate($db,'admin:'.($_SERVER['REMOTE_ADDR']??''),20,600);
        if ($action==='clear_diagnostics') {
            if (!logged($t)) throw new \InvalidArgumentException('Entre no painel para continuar.');
            require_once __DIR__.'/../api/diagnostics.php';
            $ids=explode(',',(string)($_POST['reports']??''));
            $_SESSION['cleared_reports']=diagClear($ids);
            header('Location: ./?page=diagnostics',true,303);
            exit;
        }
        if (in_array($action,['client_edit','client_remove'],true)) {
            if (!logged($t)) throw new \InvalidArgumentException('Entre no painel para continuar.');
            clientTable($db);
            clientEdit($db,installationSettings(require __DIR__.'/../api/settings.php',$db),$_POST);
            $_SESSION['saved']=true;
            header('Location: ./?page=clients',true,303);exit;
        }
        $db->exec('BEGIN IMMEDIATE');$transaction=true;
        $t=installation($db);
        if($action==='login'){
            if(($_POST['user']??'')!=='admin' || !password_verify((string)($_POST['password']??''),$t['password']))throw new \InvalidArgumentException('Usuário ou senha incorretos.');
        } elseif(!logged($t))throw new \InvalidArgumentException('Entre no painel para continuar.');
        elseif($action==='logout') $_SESSION=[];
        elseif($action==='brand'){
            $t['branding']['name']=nameInput();
            foreach(['icon','logo','login_background','home_background'] as $k)$t['branding'][$k]=saveImage($db,$k,$t['branding'][$k]);
        } elseif($action==='server'){
            $id=(int)($_POST['id']??0);
            $url=inputUrl(trim((string)($_POST['url']??'')),false);
            foreach($t['servers'] as $s)if($s['url']===$url && $s['id']!==$id)throw new \InvalidArgumentException('Este DNS já está cadastrado.');
            if(!$id)$id=$t['next_id']++;
            elseif(!in_array($id,array_column($t['servers'],'id'),true))throw new \InvalidArgumentException('Servidor removido. Atualize a página.');
            $server=['id'=>$id,'name'=>nameInput(),'url'=>$url,'priority'=>max(1,min(999,(int)($_POST['priority']??100))),
                'enabled'=>isset($_POST['enabled']),'http'=>isset($_POST['http']),'retry_http'=>isset($_POST['retry_http'])];
            $t['servers']=array_values(array_filter($t['servers'],static function($s)use($id){return $s['id']!==$id;}));
            $t['servers'][]=$server;
            if(isset($_POST['preferred']) && $server['enabled'])$t['preferred']=$id;
            elseif($t['preferred']===$id)$t['preferred']=0;
        } elseif($action==='delete'){
            $id=(int)($_POST['id']??0);
            $t['servers']=array_values(array_filter($t['servers'],static function($s)use($id){return $s['id']!==$id;}));
            if($t['preferred']===$id)$t['preferred']=0;
        } elseif($action==='services'){
            $t['youtube']=isset($_POST['youtube']);
            $t['music']=isset($_POST['music']);
            $key=trim((string)($_POST['youtube_key']??''));
            if($key!=='')$t['youtube_key']=$key;
            if(isset($_POST['clear_key']))unset($t['youtube_key']);
        } elseif($action==='password'){
            if(!password_verify((string)($_POST['password']??''),$t['password']))throw new \InvalidArgumentException('Senha atual incorreta.');
            $t['password']=passwordInput();
        } else throw new \InvalidArgumentException('Ação inválida.');
        if(!in_array($action,['login','logout'],true))$db->prepare('UPDATE installation SET config=? WHERE id=1')->execute([json_encode($t,JSON_THROW_ON_ERROR)]);
        $db->exec('COMMIT');$transaction=false;
        if(in_array($action,['login','password'],true))authorize($t);
        $_SESSION['saved']=!in_array($action,['login','logout'],true);
        $tab=['brand'=>'brand','password'=>'profile','services'=>'services'][$action]??'servers';
        header('Location: ./?page='.$tab,true,303);exit;
    }catch(\Throwable $e){
        if($transaction)$db->exec('ROLLBACK');
        $t=installation($db);
        $error=$e instanceof \InvalidArgumentException || $e instanceof Failure ? $e->getMessage():'Não foi possível salvar. Tente novamente.';
    }
}
if(logged($t) && ($_GET['page']??'')==='diagnostics'){
    require_once __DIR__.'/../api/diagnostics.php';
    $_GET['report']=strtoupper(trim(is_string($_GET['report']??null)?$_GET['report']:''));
    if(isset($_GET['download'])){
        $rows=$_GET['report']!==''?diagRows($_GET['report']):[];
        if(!$rows){http_response_code(404);exit('Registro não encontrado.');}
        header('Content-Type: text/plain; charset=UTF-8');
        header('X-Content-Type-Options: nosniff');
        header('Content-Disposition: attachment; filename="WebPlayer-'.$rows[0]['id'].'.txt"');
        echo "\xEF\xBB\xBF".diagText($rows[0]);exit;
    }
}
require __DIR__.'/view.php';
