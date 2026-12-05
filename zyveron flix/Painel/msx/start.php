<?php
declare(strict_types=1);
require __DIR__.'/identity.php';
header('Content-Type: application/json; charset=utf-8');
header('Access-Control-Allow-Origin: *');
header('Cache-Control: no-store');
header('X-Content-Type-Options: nosniff');
$launcher = ['icon'=>'live-tv', 'color'=>'msx-black-soft'];
if ($identity['icon'] !== '') $launcher = ['image'=>$identity['icon'], 'icon'=>'blank', 'color'=>'msx-black-soft'];
$folder = rtrim(dirname($_SERVER['SCRIPT_NAME'] ?? '/msx/start.php'), '/');
echo json_encode([
    'name'=>$identity['name'],
    'version'=>'1.1.0',
    'parameter'=>'content:https://{SERVER}'.$folder.'/portal.php',
    'launcher'=>$launcher
], JSON_UNESCAPED_SLASHES|JSON_UNESCAPED_UNICODE);
