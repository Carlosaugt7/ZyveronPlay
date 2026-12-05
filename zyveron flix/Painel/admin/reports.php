<?php
namespace MaxTv;
if(!isset($t)||!logged($t))exit;
$id=is_string($_GET['report']??null)?$_GET['report']:'';
$rows=diagRows($id);
?>
<section class="reports">
<h2>Diagnóstico de reprodução</h2>
<?php if(isset($_SESSION['cleared_reports'])):?>
<p role="status"><?=h($_SESSION['cleared_reports'])?> registro(s) removido(s).</p>
<?php unset($_SESSION['cleared_reports']);endif;?>
<p>Abra o conteúdo na TV. A lista se atualiza a cada 10 segundos. Cada reprodução tem um código. Se falhar, o código aparece na tela do aparelho.</p>
<p>Compare o código exibido na TV com o registro abaixo. Um HTTP 206 confirma a entrega de uma parte do arquivo. Confira também se a TV iniciou a reprodução.</p>
<p>Horário de Brasília · Até 400 registros dos últimos 3 dias. O relatório não inclui senhas, links de vídeo ou endereços IP.</p>
<form method="get"><input type="hidden" name="page" value="diagnostics">
<label>Código da TV<input name="report" maxlength="10" value="<?=h($id)?>" placeholder="Ex. A12BC34DEF"></label>
<button type="submit">Consultar</button> <a class="secondary" href="?page=diagnostics">Ver todos</a></form>
<?php if($id===''):?><div id="recent-diagnostics">
<?php if($rows):?><details class="clear-diagnostics"><summary>Limpar registros</summary>
<form method="post" action="?page=diagnostics">
<?php action('clear_diagnostics');?>
<input type="hidden" name="reports" value="<?=h(implode(',',array_column($rows,'id')))?>">
<p>Excluir os <?=count($rows)?> diagnósticos desta lista? Os relatórios baixados continuam disponíveis no seu computador.</p>
<button type="button" class="secondary" data-cancel-clear>Cancelar</button>
<button type="submit">Confirmar limpeza</button></form></details><?php endif;endif;?>
<?php if(!$rows):?><p>Nenhum registro encontrado. Reabra o WebPlayer atualizado e tente assistir.</p><?php endif;?>
<?php if($id!=='' && $rows):?>
<a class="secondary" href="?page=diagnostics&amp;report=<?=h($id)?>&amp;download=1">Baixar relatório para a hospedagem (.txt)</a>
<pre><?=h(diagText($rows[0]))?></pre>
<?php else: foreach($rows as $r):?>
<article><div><strong><?=h($r['state'])?> · <?=h($r['kind'])?> #<?=h($r['item'])?></strong>
<p><?=h(diagTime((int)$r['created']))?> · <?=h($r['device'])?> · Servidor #<?=h($r['server'])?></p>
<small>Código <?=h($r['id'])?></small></div>
<a class="secondary" href="?page=diagnostics&amp;report=<?=h($r['id'])?>">Detalhes e relatório</a></article>
<?php endforeach;endif;?>
<?php if($id===''):?></div><?php endif;?>
</section>

