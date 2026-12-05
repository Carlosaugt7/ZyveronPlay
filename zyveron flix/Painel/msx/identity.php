<?php
declare(strict_types=1);
require_once __DIR__.'/../api/runtime.php';
require_once __DIR__.'/../api/tv-branding.php';
$identity = ['name'=>'Zyveron Flix', 'icon'=>''];
try {
    $config = require __DIR__.'/../api/settings.php';
    $remote = \MaxTv\tvBranding($config, \MaxTv\storage($config), static function(string $url): array {
        return \MaxTv\httpJson($url);
    });
    $identity = array_merge($identity, $remote);
} catch (Throwable $e) {
    // The default launcher remains available while the panel is unreachable.
}
