<?php
declare(strict_types=1);
namespace MaxTv;

function tvBranding(array $cfg, \PDO $db, callable $fetch): array {
    if(!empty($cfg['local_panel'])) { require_once __DIR__.'/tenant.php'; return publicBrand(installation($db)); }
    if (empty($cfg['msx_branding_path'])) return [];
    $path = $cfg['msx_branding_path'];
    if (!is_string($path) || !preg_match('~^/[a-zA-Z0-9/_-]+\.php$~D', $path)) return [];
    $url = rtrim(safeBase($cfg['panel_base']), '/').$path;
    try {
        return cached($db, 'tv-branding:'.hash('sha256',$url), 30, static function() use($fetch,$url): array {
            $raw = $fetch($url);
            if (empty($raw['ok']) || !is_array($raw['branding'] ?? null)) return [];
            $result = [];
            $name = trim(text($raw['branding']['name'] ?? ''));
            if ($name !== '' && strlen($name) <= 120) $result['name'] = $name;
            foreach (['icon','logo','login_background','home_background'] as $key) {
                $image = mediaImage($raw['branding'][$key] ?? '');
                if ($image !== '') $result[$key] = $image;
            }
            return $result;
        });
    } catch (\Throwable $e) {
        return [];
    }
}
