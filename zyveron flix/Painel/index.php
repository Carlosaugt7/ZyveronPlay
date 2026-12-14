<?php
// Both entry files work independently. Keep the embedded copy in sync when packaging.
header('Content-Type: text/html; charset=utf-8');
header('Cache-Control: no-cache');
header("Content-Security-Policy: default-src 'self'; script-src 'self' https://www.youtube.com https://s.ytimg.com; style-src 'self' 'unsafe-inline'; img-src 'self' https: http: data: blob:; connect-src 'self' https: http: blob:; media-src 'self' https: http: blob:; frame-src https://www.youtube.com https://open.spotify.com; worker-src 'self' blob:; object-src 'none'; base-uri 'none'; frame-ancestors 'self'; form-action 'self'");
define('MAX_RENDER_ENTRY',true);
try {
    require_once __DIR__.'/api/launch.php';
    $brand=\MaxTv\launchBrand();
    $escape=static function($v){return htmlspecialchars($v,ENT_QUOTES|ENT_SUBSTITUTE,'UTF-8');};
    $replace=[
        '<title>WebPlayer</title>'=>'<title>'.$escape($brand['name']).'</title>',
        '<title>Zyveron Flix</title>'=>'<title>'.$escape($brand['name']).'</title>',
        'api/launch.php?image=logo'=>$escape($brand['logo']),
        'api/launch.php?image=icon'=>$escape($brand['icon'])
    ];
    ob_start(static function($html)use($replace){return strtr($html,$replace);});
} catch (\Throwable $e) {
    // The static entry can still show connection status and offer a retry.
}
$entry=__DIR__.'/index.html';
if (is_file($entry) && is_readable($entry) && filesize($entry)>0) {
    readfile($entry);
    exit;
}
?>
<!doctype html>
<html lang="pt-BR">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <meta name="referrer" content="strict-origin-when-cross-origin">
  <title>Zyveron Flix</title>
  <link rel="icon" href="api/launch.php?image=icon">
  <link rel="stylesheet" href="ui/app.css?v=46">
  <link rel="stylesheet" href="player/player.css?v=18">
  <link rel="stylesheet" href="ui/cinema.css?v=30.4">
  <link rel="stylesheet" href="ui/services.css?v=33.0">
  <link rel="stylesheet" href="ui/home-v2.css?v=2.0">
</head>
<body>
  <div id="app"><main class="splash"><img src="api/launch.php?image=logo" fetchpriority="high" alt=""><p role="status">Conectando ao painel…</p></main></div>
  <div id="dialog-root"></div><div id="notice" role="status" aria-live="polite"></div>
  <noscript>Ative o JavaScript no navegador para acessar o Zyveron Flix.</noscript>
  <script src="player/player.js?v=46.0"></script>
  <script src="ui/qrcode.js"></script>
  <script src="ui/app.js?v=52.0"></script>
</body>
</html>
