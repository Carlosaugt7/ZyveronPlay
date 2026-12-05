<?php
declare(strict_types=1);
namespace MaxTv;
function saveImage(\PDO $db,string $key,string $old): string {
    $file=$_FILES['upload_'.$key]??null;
    if(!$file || $file['error']===UPLOAD_ERR_NO_FILE){
        $url=trim((string)($_POST[$key]??''));
        if(isset($_POST['remove_'.$key]))return '';
        return $url===displayImage($old)?$old:inputUrl($url,true);
    }
    if($file['error']!==UPLOAD_ERR_OK || $file['size']>5*1024*1024 || !is_uploaded_file($file['tmp_name']))
        throw new \InvalidArgumentException('Confira o limite de upload da hospedagem. O painel aceita até 5 MB por imagem.');
    $info=@getimagesize($file['tmp_name']);
    if(!$info || !in_array($info['mime'],['image/png','image/jpeg','image/webp'],true) || $info[0]>8192 || $info[1]>8192)
        throw new \InvalidArgumentException('Escolha uma imagem PNG, JPEG ou WebP de até 8192 pixels por lado.');
    $bytes=file_get_contents($file['tmp_name']);
    $id=hash('sha256',$bytes);
    $db->exec('CREATE TABLE IF NOT EXISTS brand_images(id TEXT PRIMARY KEY,mime TEXT NOT NULL,bytes BLOB NOT NULL)');
    $q=$db->prepare('INSERT OR IGNORE INTO brand_images VALUES(?,?,?)');
    $q->bindValue(1,$id);$q->bindValue(2,$info['mime']);$q->bindValue(3,$bytes,\PDO::PARAM_LOB);$q->execute();
    return 'upload:'.$id;
}
