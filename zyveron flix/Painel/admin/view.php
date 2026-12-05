<?php
namespace MaxTv;
if(!isset($t))exit;
function input($label,$name,$value='',$type='text',$required=true){?>
<label><?=h($label)?><input name="<?=h($name)?>" type="<?=h($type)?>" value="<?=h($value)?>" <?=$required?'required':''?>></label>
<?php }
function check($label,$name,$checked){?><label class="check"><input type="checkbox" name="<?=h($name)?>" <?=$checked?'checked':''?>><?=h($label)?></label><?php }
function action($value){token();?><input type="hidden" name="action" value="<?=h($value)?>"><?php }
function icon($name){?><img class="icon" alt="" src="../assets/icons/<?=h($name)?>.svg"><?php }
$tabs=['servers'=>['DNS / Servidores','TvMinimalPlay'],'clients'=>['Clientes','User'],'diagnostics'=>['Diagnóstico','Info'],'brand'=>['Identidade visual','Layers'],'services'=>['Vídeos e músicas','Play'],'profile'=>['Minha conta','User']];
$page=isset($tabs[$_GET['page']??''])?$_GET['page']:'servers';
$brand=publicBrand($t);
$logo=$brand['logo']?:'../assets/zyveron-flix-logo.png';
$edit=null;
foreach($t['servers'] as $s)if($s['id']===(int)($_GET['edit']??0))$edit=$s;
?><!doctype html><html lang="pt-BR"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title><?=h($brand['name'])?> · Administração</title><link rel="stylesheet" href="admin.css?v=46"><script defer src="admin.js?v=46"></script></head>
<body class="<?=logged($t)?'dashboard':'auth'?>">
<?php if(!logged($t)):?>
<main class="login"><img class="logo" src="<?=h($logo)?>" alt="<?=h($brand['name'])?>"><section>
<small>Administração</small><h1>Entrar no painel</h1>
<?php if($error):?><p role="alert"><?=h($error)?></p><?php endif;?>
<form method="post"><?php action('login');input('Usuário','user');input('Senha','password','','password');?><button>Entrar</button>
</form><a class="sub" href="../">Voltar ao WebPlayer</a></section></main>
<?php else:?>
<aside><img class="logo" src="<?=h($logo)?>" alt="<?=h($brand['name'])?>"><small>Administração</small><nav>
<?php foreach($tabs as $key=>$tab): ?><a href="?page=<?=$key?>" <?=$page===$key?'aria-current="page"':''?>><?php icon($tab[1]);?><?=h($tab[0])?></a><?php endforeach;?>
</nav><form method="post"><?php action('logout');?><button class="quiet"><?php icon('LogOut');?>Sair do painel</button></form></aside>
<main><header><div><small><?=h($_SERVER['HTTP_HOST']??'')?></small><h1><?=$tabs[$page][0]?></h1></div><a class="secondary" href="../"><?php icon('Play');?>Abrir WebPlayer</a></header>
<?php if($error):?><p role="alert"><?=h($error)?></p><?php endif;?>
<?php if(!empty($_SESSION['saved'])):unset($_SESSION['saved']);?><p role="status">Alterações salvas.</p><?php endif;?>
<?php if($page==='diagnostics'):require __DIR__.'/reports.php';elseif($page==='clients'):require __DIR__.'/clients.php';elseif($page==='servers'):?>
<?php if($edit || isset($_GET['new']) || !$t['servers']):
$s=$edit??['id'=>0,'name'=>'','url'=>'','priority'=>100,'enabled'=>true,'http'=>false];?>
<section><h2><?=$edit?'Editar servidor':'Adicionar servidor'?></h2><form method="post"><?php action('server');?>
<input type="hidden" name="id" value="<?=$s['id']?>"><div class="fields"><?php input('Nome','name',$s['name']);input('URL / DNS','url',$s['url'],'url');input('Prioridade','priority',$s['priority'],'number');?></div>
<?php check('Ativo','enabled',$s['enabled']);check('Servidor principal','preferred',!$t['servers'] || $s['id']===$t['preferred']);check('Usar HTTP como conexão principal (sem criptografia)','http',$s['http']);check('Tentar HTTP se o HTTPS falhar (login e mídia sem criptografia até o provedor, somente DNS http://)','retry_http',$s['retry_http']??false);?>
<div class="actions"><button>Salvar servidor</button><a class="secondary" href="./">Cancelar</a></div></form></section>
<?php elseif(isset($_GET['delete'])):foreach($t['servers'] as $s):if($s['id']!==(int)$_GET['delete'])continue;?>
<section><h2>Excluir <?=h($s['name'])?>?</h2><form method="post" class="actions"><?php action('delete');?><input type="hidden" name="id" value="<?=$s['id']?>"><a class="secondary" href="./">Cancelar</a><button>Excluir servidor</button></form></section>
<?php endforeach;else:?>
<div class="toolbar"><h2>Servidores cadastrados <span><?=count($t['servers'])?></span></h2><a class="primary" href="?new=1">＋ Adicionar servidor</a></div>
<section class="list"><?php usort($t['servers'],static function($a,$b){return [$a['priority'],$a['id']]<=>[$b['priority'],$b['id']];});foreach($t['servers'] as $s):?>
<article><div class="server"><strong><?=h($s['name'])?></strong><?php if($s['id']===$t['preferred']):?><em>Principal</em><?php endif;?><p><?=h($s['url'])?></p></div>
<span>Prioridade <?=$s['priority']?></span><span class="<?=$s['enabled']?'active':'off'?>"><?=$s['enabled']?'Ativo':'Inativo'?></span>
<div class="actions"><a class="secondary" href="?edit=<?=$s['id']?>">Editar</a><a class="remove" href="?delete=<?=$s['id']?>">Excluir</a></div></article><?php endforeach;?></section>
<?php endif;elseif($page==='brand'):?>
<form method="post" enctype="multipart/form-data"><?php action('brand');?><section><h2>Media Station X</h2><?php input('Nome do aplicativo','name',$brand['name']);?><p>Escolha uma imagem PNG, JPEG ou WebP de até 5 MB ou informe uma URL HTTPS.</p></section>
<div class="images"><?php foreach(['logo'=>'Logotipo do WebPlayer','icon'=>'Ícone do Media Station X','login_background'=>'Fundo do login','home_background'=>'Fundo do início'] as $k=>$label):?>
<section><h2><?=$label?></h2><div class="preview"><img alt="" <?=$brand[$k]?'src="'.h($brand[$k]).'"':'hidden'?>><span <?=$brand[$k]?'hidden':''?>>Imagem padrão</span></div>
<label>Enviar imagem<input type="file" name="upload_<?=$k?>" accept="image/png,image/jpeg,image/webp"></label>
<?php input('URL HTTPS',$k,$brand[$k],'url',false);if($brand[$k])check('Usar imagem padrão','remove_'.$k,false);?></section><?php endforeach;?></div>
<footer><button>Salvar identidade</button></footer></form>
<?php elseif($page==='services'):?><section><h2>Aplicativos do catálogo</h2><form method="post"><?php action('services');check('YouTube','youtube',$t['youtube']??true);check('Músicas e Spotify','music',$t['music']??true);?>
<p>A busca usa o catálogo público do YouTube. Você também pode configurar a YouTube Data API v3.</p>
<?php input(empty($t['youtube_key'])?'Chave da YouTube Data API':'Substituir chave do YouTube','youtube_key','','password',false);if(!empty($t['youtube_key']))check('Remover chave','clear_key',false);?>
<button>Salvar serviços</button></form></section>
<?php else:?><section><h2>Alterar senha de admin</h2><form method="post"><?php action('password');input('Senha atual','password','','password');input('Nova senha (mínimo 12 caracteres)','new_password','','password');?><button>Salvar senha</button></form></section><?php endif;?></main><?php endif;?></body></html>
