<?php
declare(strict_types=1);
require __DIR__.'/identity.php';

header('Content-Type: application/json; charset=utf-8');
header('Access-Control-Allow-Origin: *');
header('Cache-Control: no-store');
header('X-Content-Type-Options: nosniff');
$host = $_SERVER['HTTP_HOST'] ?? '';
if (!preg_match('/\A[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?(?::[0-9]{1,5})?\z/iD', $host)) {
    http_response_code(400);
    echo '{}';
    exit;
}
$dir = rtrim(dirname($_SERVER['SCRIPT_NAME']), '/');
$segments = explode('/', trim($dir, '/'));
$path = '/' . implode('/', array_map('rawurlencode', $segments));
$https = (!empty($_SERVER['HTTPS']) && $_SERVER['HTTPS'] !== 'off')
    || (int)($_SERVER['SERVER_PORT'] ?? 0) === 443
    || strtolower((string)($_SERVER['HTTP_X_FORWARDED_PROTO'] ?? '')) === 'https';
$scheme = $https ? 'https://' : 'http://';
$base = $scheme . $host . $path;
$plugin = $base . '/bridge.html';
$app = $scheme . $host . substr($path,0,strrpos($path,'/')+1) . '#msx';
echo json_encode([
    'name' => $identity['name'],
    'version' => '1.0.0',
    'headline' => $identity['name'],
    'cache' => false,
    'template' => ['type' => 'separate', 'layout' => '0,0,4,3', 'color' => 'msx-glass'],
    'items' => [
        ['title' => 'Abrir '.$identity['name'], 'icon' => 'play-circle-filled',
            'action' => 'interaction:load:' . $plugin, 'data' => ['command' => 'web']],
        ['title' => 'Assistir no Media Station X', 'icon' => 'live-tv',
            'action' => 'content:request:interaction:home@' . $plugin],
        ['title' => 'Abrir sem o plugin', 'icon' => 'open-in-browser', 'action' => 'link:' . $app]
    ]
], JSON_UNESCAPED_SLASHES | JSON_UNESCAPED_UNICODE);
