<?php
declare(strict_types=1);
namespace MaxTv;
require_once __DIR__.'/runtime.php';
header('X-Content-Type-Options: nosniff');
header("Content-Security-Policy: default-src 'none'; sandbox");
header('Access-Control-Allow-Origin: *');
$id=(string)($_GET['id']??'');
if(!preg_match('/^[a-f0-9]{64}$/D',$id)){http_response_code(404);exit;}
$db=storage(require __DIR__.'/settings.php');
$q=$db->prepare('SELECT mime,bytes FROM brand_images WHERE id=?');
$q->execute([$id]);
$image=$q->fetch(\PDO::FETCH_ASSOC);
if(!$image){http_response_code(404);exit;}
header('Cache-Control: public, max-age=86400, immutable');
header('Content-Type: '.$image['mime']);
echo $image['bytes'];
