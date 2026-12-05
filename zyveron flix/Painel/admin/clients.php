<?php
namespace MaxTv;
if (!isset($t) || !logged($t)) exit;
clientTable($db);
$db->prepare('DELETE FROM clients WHERE deadline<=?')->execute([time()]);
$servers=array_column($t['servers'],null,'id');
$id=(string)($_GET['client']??'');
$r=$id!==''?clientRow($db,$id):null;
if ($r && $error && ($_POST['action']??'')==='client_edit' && ($_POST['client']??'')===$id) {
    foreach (['label','server','username'] as $field)
        if (is_string($_POST[$field]??null)) $r[$field]=$_POST[$field];
}
if ($id!==''):
if (!$r):?><section>Este acesso já foi encerrado. <a href="?page=clients">Voltar</a></section>
<?php else:$remove=isset($_GET['remove']);?>
<section class="client-form">
<small>Aparelho <?=h(substr($r['device'],-8))?></small>
<h2><?=$remove?'Excluir acesso':'Editar cliente'?> · <?=h($r['label']?:$r['username'])?></h2>
<form method="post" autocomplete="off">
<?php action($remove?'client_remove':'client_edit');?>
<input type="hidden" name="client" value="<?=h($id)?>"><input type="hidden" name="revision" value="<?=h($r['revision'])?>">
<?php if ($remove):?>
<p>O aparelho voltará ao login quando se conectar ao MX. Esta ação encerra apenas este acesso. A assinatura no provedor e os demais aparelhos continuam ativos.</p>
<?php else:?>
<label>Nome do cliente ou aparelho<input name="label" maxlength="100" placeholder="Ex. João · TV da sala" value="<?=h($r['label'])?>"></label>
<label>Servidor / DNS<select name="server" required>
<?php if(empty($servers[$r['server']]['enabled'])):?><option value="">Escolha um servidor ativo</option><?php endif;?>
<?php foreach($servers as $s):if(!$s['enabled'])continue;?>
<option value="<?=h($s['id'])?>" <?=(string)$s['id']===$r['server']?'selected':''?>><?=h($s['name'].' · '.$s['url'])?></option>
<?php endforeach;?></select></label>
<div class="fields"><label>Usuário<input name="username" maxlength="128" autocomplete="off" required value="<?=h($r['username'])?>"></label>
<label>Nova senha do provedor<input name="password" type="password" maxlength="256" autocomplete="new-password" placeholder="Em branco para manter o acesso"></label></div>
<p>Para mudar apenas o nome, deixe a senha em branco. Para trocar o DNS ou o usuário, informe a senha desse acesso. O MX valida os dados e atualiza o catálogo no aparelho conectado.</p>
<?php endif;?>
<div class="actions"><a class="secondary" href="?page=clients">Cancelar</a><button><?=$remove?'Excluir e desconectar':'Salvar alterações'?></button></div>
</form></section>
<?php endif;else:
$search=trim(substr((string)($_GET['q']??''),0,100));
$pageNum=max(1,min(100000,(int)($_GET['n']??1)));
$where=" WHERE instr(lower(label||' '||username||' '||device),lower(?))>0";
$q=$db->prepare('SELECT count(*) FROM clients'.$where);$q->execute([$search]);$count=(int)$q->fetchColumn();
$pageNum=min($pageNum,max(1,(int)ceil($count/40)));
$q=$db->prepare("SELECT id,device,label,username,server,seen,pending<>'' AS waiting FROM clients".$where.' ORDER BY seen DESC,id LIMIT 40 OFFSET '.(($pageNum-1)*40));$q->execute([$search]);
?>
<div class="toolbar"><h2>Aparelhos cadastrados <span><?=$count?></span></h2><a class="secondary" href="?page=clients">Atualizar</a></div>
<p>Cada acesso aparece automaticamente após o login ou a próxima conexão. Você pode identificar cada aparelho pelos últimos oito caracteres do código em Configurações.</p>
<form class="client-search" method="get"><input type="hidden" name="page" value="clients"><input aria-label="Pesquisar clientes" name="q" value="<?=h($search)?>" placeholder="Nome, usuário ou código do aparelho"><button>Buscar</button></form>
<section class="list">
<?php if(!$count):?><p>Nenhum aparelho encontrado.</p><?php endif;?>
<?php foreach($q as $row):$age=max(0,time()-(int)$row['seen']);$url='?page=clients&amp;client='.h($row['id']);?>
<article><div class="server"><strong><?=h($row['label']?:$row['username'])?></strong>
<p>Usuário <?=h($row['username'])?> · <?=h($servers[$row['server']]['name']??'Servidor removido')?></p>
<small>Aparelho <?=h(substr($row['device'],-8))?></small></div>
<span class="<?=$age<35?'active':'off'?>"><?=$row['waiting']?'Atualização pendente':($age<35?'Conectado':($age<60?'Há menos de 1 min':($age<3600?'Há '.intdiv($age,60).' min':($age<86400?'Há '.intdiv($age,3600).' h':'Há '.intdiv($age,86400).' dia(s)'))))?></span>
<div class="actions"><a class="secondary" href="<?=$url?>">Editar</a><a class="remove" href="<?=$url?>&amp;remove=1">Excluir</a></div></article>
<?php endforeach;?></section><div class="actions">
<?php if($pageNum>1):?><a class="secondary" href="?page=clients&amp;q=<?=rawurlencode($search)?>&amp;n=<?=$pageNum-1?>">Anterior</a><?php endif;?>
<?php if($pageNum*40<$count):?><a class="secondary" href="?page=clients&amp;q=<?=rawurlencode($search)?>&amp;n=<?=$pageNum+1?>">Próxima</a><?php endif;?></div>
<?php endif;?>
