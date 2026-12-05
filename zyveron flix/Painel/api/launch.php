<?php
declare(strict_types=1);
namespace MaxTv;
require_once __DIR__.'/runtime.php';
require_once __DIR__.'/tenant.php';

// Read the installation only. Opening the splash must not wait for provider login.
function launchBrand(): array {
    $cfg=require __DIR__.'/settings.php';
    $brand=!empty($cfg['local_panel']) ? installation(storage($cfg))['branding'] : [];
    $asset=static function(string $value): string {
        if (preg_match('/^upload:([a-f0-9]{64})$/D',$value,$m)) return 'api/image.php?id='.$m[1];
        return mediaImage($value);
    };
    $logo=$asset($brand['logo']??'') ?: 'assets/zyveron-flix-logo.png';
    return ['name'=>trim($brand['name']??'') ?: 'Zyveron Flix','logo'=>$logo,'icon'=>$asset($brand['icon']??'') ?: $logo];
}

// Static index.html uses this endpoint when the host prefers HTML over PHP.
if (!defined('MAX_RENDER_ENTRY')) {
    header('Cache-Control: no-store');
    try {
        $brand=launchBrand();
        $url=$brand[($_GET['image']??'')==='icon'?'icon':'logo'];
        header('Location: '.(strpos($url,'https://')===0?'':'../').$url,true,302);
    } catch (\Throwable $e) {http_response_code(503);}
    exit;
}
