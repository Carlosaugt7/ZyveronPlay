<?php
declare(strict_types=1);

require_once __DIR__ . '/common.php';
sendCorsHeaders();

$action = trim((string)($_GET['action'] ?? 'home'));

function normalizeDeezerTracks(array $rows): array {
    $out = [];
    foreach ($rows as $r) {
        if (!is_array($r) || empty($r['title'])) continue;
        $cover = $r['album']['cover_xl'] ?? $r['album']['cover_big'] ?? $r['album']['cover_medium'] ?? ($r['artist']['picture_big'] ?? '');
        $out[] = [
            'id' => 'dz_' . (string)($r['id'] ?? md5((string)$r['title'])),
            'title' => (string)$r['title'],
            'artist' => (string)($r['artist']['name'] ?? 'Artista'),
            'album' => (string)($r['album']['title'] ?? ''),
            'cover' => (string)$cover,
            'duration' => (int)($r['duration'] ?? 0),
            'source' => 'deezer',
        ];
    }
    return $out;
}

function searchItunes(string $query, int $limit = 24): array {
    $url = 'https://itunes.apple.com/search?country=BR&media=music&entity=song&limit=' . $limit . '&term=' . rawurlencode($query);
    $data = httpGetJson($url, 8);
    if (!$data || empty($data['results']) || !is_array($data['results'])) return [];
    $out = [];
    foreach ($data['results'] as $r) {
        if (empty($r['trackName'])) continue;
        $art = (string)($r['artworkUrl100'] ?? '');
        if ($art !== '') $art = str_replace('100x100bb', '600x600bb', $art);
        $out[] = [
            'id' => 'it_' . (string)($r['trackId'] ?? md5((string)$r['trackName'])),
            'title' => (string)$r['trackName'],
            'artist' => (string)($r['artistName'] ?? 'Artista'),
            'album' => (string)($r['collectionName'] ?? ''),
            'cover' => $art,
            'duration' => (int)round(((int)($r['trackTimeMillis'] ?? 0)) / 1000),
            'source' => 'itunes',
        ];
    }
    return $out;
}

function searchTracks(string $query, int $limit = 28): array {
    $query = trim($query);
    if ($query === '') return [];
    $ck = 'trk:' . md5(mb_strtolower($query) . ':' . $limit);
    $cached = cacheGet($ck);
    if (is_array($cached)) return $cached;

    $dz = httpGetJson('https://api.deezer.com/search?limit=' . $limit . '&q=' . rawurlencode($query), 8);
    $tracks = !empty($dz['data']) && is_array($dz['data']) ? normalizeDeezerTracks($dz['data']) : [];
    if (count($tracks) < 6) {
        $it = searchItunes($query, $limit);
        $seen = [];
        foreach ($tracks as $t) $seen[mb_strtolower($t['title'] . '|' . $t['artist'])] = true;
        foreach ($it as $t) {
            $k = mb_strtolower($t['title'] . '|' . $t['artist']);
            if (!isset($seen[$k])) {
                $tracks[] = $t;
                $seen[$k] = true;
            }
        }
    }
    if ($tracks) cacheSet($ck, $tracks, 1800);
    return $tracks;
}

function searchYouTube(string $query, int $limit = 16): array {
    $query = trim($query);
    if ($query === '') return [];
    $ck = 'yt2:' . md5(mb_strtolower($query) . ':' . $limit);
    $cached = cacheGet($ck);
    if (is_array($cached)) return $cached;

    $url = 'https://www.youtube.com/results?hl=pt&gl=BR&search_query=' . rawurlencode($query);
    $ch = curl_init($url);
    $html = '';
    curl_setopt_array($ch, [
        CURLOPT_RETURNTRANSFER => true,
        CURLOPT_FOLLOWLOCATION => true,
        CURLOPT_ENCODING => '',
        CURLOPT_CONNECTTIMEOUT => 5,
        CURLOPT_TIMEOUT => 12,
        CURLOPT_HTTPHEADER => [
            'User-Agent: Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36',
            'Accept-Language: pt-BR,pt;q=0.9,en;q=0.8',
            'Cookie: SOCS=CAI',
        ],
    ]);
    $html = (string)curl_exec($ch);
    $status = (int)curl_getinfo($ch, CURLINFO_RESPONSE_CODE);
    curl_close($ch);
    if ($status !== 200 || $html === '') return [];

    $items = [];
    if (preg_match('/var\s+ytInitialData\s*=\s*(\{.+?\});\s*<\/script>/s', $html, $m)) {
        $json = json_decode($m[1], true);
        $walk = static function ($node) use (&$walk, &$items, $limit): void {
            if (!is_array($node) || count($items) >= $limit) return;
            if (isset($node['lockupViewModel'])) {
                $v = $node['lockupViewModel'];
                $id = (string)($v['contentId'] ?? '');
                $meta = $v['metadata']['lockupMetadataViewModel'] ?? [];
                if (preg_match('/^[a-zA-Z0-9_-]{11}$/D', $id) && isset($meta['title']['content']) && !isset($items[$id])) {
                    $items[$id] = [
                        'id' => $id,
                        'title' => (string)$meta['title']['content'],
                        'channel' => (string)($meta['metadata']['contentMetadataViewModel']['metadataRows'][0]['metadataParts'][0]['text']['content'] ?? 'YouTube'),
                        'duration' => '',
                        'views' => '',
                        'thumbnail' => 'https://i.ytimg.com/vi/' . $id . '/hqdefault.jpg',
                    ];
                }
                return;
            }
            if (isset($node['videoRenderer'])) {
                $v = $node['videoRenderer'];
                $id = (string)($v['videoId'] ?? '');
                $title = (string)($v['title']['runs'][0]['text'] ?? '');
                if (preg_match('/^[a-zA-Z0-9_-]{11}$/D', $id) && $title !== '' && !isset($items[$id])) {
                    $items[$id] = [
                        'id' => $id,
                        'title' => $title,
                        'channel' => (string)($v['ownerText']['runs'][0]['text'] ?? ($v['longBylineText']['runs'][0]['text'] ?? 'YouTube')),
                        'duration' => (string)($v['lengthText']['simpleText'] ?? ''),
                        'views' => (string)($v['shortViewCountText']['simpleText'] ?? ''),
                        'thumbnail' => 'https://i.ytimg.com/vi/' . $id . '/hqdefault.jpg',
                    ];
                }
                return;
            }
            foreach ($node as $child) {
                if (is_array($child)) $walk($child);
            }
        };
        $walk($json['contents'] ?? []);
    }
    $items = array_values($items);
    if ($items) cacheSet($ck, $items, 1200);
    return $items;
}

function resolveViaInnertube(string $videoId): ?array {
    $clients = [
        [
            'name' => 'ANDROID_VR',
            'version' => '1.60.19',
            'ua' => 'com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip',
            'androidSdk' => 32,
        ],
        [
            'name' => 'IOS',
            'version' => '19.45.4',
            'ua' => 'com.google.ios.youtube/19.45.4 (iPhone16,2; U; CPU iOS 18_1_0 like Mac OS X;)',
            'androidSdk' => null,
        ],
    ];
    foreach ($clients as $c) {
        $clientObj = [
            'clientName' => $c['name'],
            'clientVersion' => $c['version'],
            'hl' => 'pt',
            'gl' => 'BR',
        ];
        if ($c['androidSdk'] !== null) $clientObj['androidSdkVersion'] = $c['androidSdk'];
        $payload = json_encode([
            'context' => ['client' => $clientObj],
            'videoId' => $videoId,
            'contentCheckOk' => true,
            'racyCheckOk' => true,
        ]);
        $ch = curl_init('https://www.youtube.com/youtubei/v1/player?prettyPrint=false');
        curl_setopt_array($ch, [
            CURLOPT_RETURNTRANSFER => true,
            CURLOPT_POST => true,
            CURLOPT_POSTFIELDS => $payload,
            CURLOPT_CONNECTTIMEOUT => 5,
            CURLOPT_TIMEOUT => 9,
            CURLOPT_HTTPHEADER => [
                'Content-Type: application/json',
                'User-Agent: ' . $c['ua'],
                'Origin: https://www.youtube.com',
            ],
        ]);
        $raw = (string)curl_exec($ch);
        $code = (int)curl_getinfo($ch, CURLINFO_RESPONSE_CODE);
        curl_close($ch);
        if ($code !== 200 || $raw === '') continue;
        $data = json_decode($raw, true);
        if (!is_array($data)) continue;
        $sd = $data['streamingData'] ?? [];
        foreach (['adaptiveFormats', 'formats'] as $group) {
            foreach (($sd[$group] ?? []) as $fmt) {
                $url = (string)($fmt['url'] ?? '');
                $mime = (string)($fmt['mimeType'] ?? '');
                $itag = (int)($fmt['itag'] ?? 0);
                if ($url !== '' && (stripos($mime, 'audio/mp4') === 0 || $itag === 18)) {
                    return ['url' => $url, 'videoId' => $videoId, 'mime' => $itag === 18 ? 'video/mp4' : 'audio/mp4', 'ext' => 'm4a', 'ua' => $c['ua']];
                }
            }
            foreach (($sd[$group] ?? []) as $fmt) {
                $url = (string)($fmt['url'] ?? '');
                $mime = (string)($fmt['mimeType'] ?? '');
                if ($url !== '' && stripos($mime, 'audio/') === 0) {
                    return ['url' => $url, 'videoId' => $videoId, 'mime' => 'audio/webm', 'ext' => 'webm', 'ua' => $c['ua']];
                }
            }
        }
    }
    return null;
}

function resolveVideoIdForTrack(string $title, string $artist, string $videoId = ''): string {
    if ($videoId !== '') return preg_replace('/[^a-zA-Z0-9_-]/', '', $videoId);
    $q = trim($artist . ' ' . $title . ' audio');
    $yt = searchYouTube($q, 6);
    if (!$yt) $yt = searchYouTube(trim($artist . ' ' . $title), 6);
    return $yt[0]['id'] ?? '';
}

function resolveViaAudius(string $title, string $artist, int $duration = 0): ?array {
    $cleanTitle = trim(preg_replace('/\([^)]*\)|\[[^\]]*\]/', '', $title) ?? $title);
    $q = trim($artist . ' ' . $cleanTitle);
    if ($q === '') return null;
    $url = 'https://discoveryprovider.audius.co/v1/tracks/search?limit=8&query=' . rawurlencode($q);
    $data = httpGetJson($url, 7);
    if (!$data || empty($data['data']) || !is_array($data['data'])) return null;

    $titleWords = array_values(array_filter(preg_split('/\s+/u', mb_strtolower($cleanTitle)) ?: [], static function ($w) {
        return mb_strlen($w) >= 3;
    }));
    $artistWords = array_values(array_filter(preg_split('/\s+/u', mb_strtolower($artist)) ?: [], static function ($w) {
        return mb_strlen($w) >= 3;
    }));

    $best = null;
    $bestScore = -1;
    foreach ($data['data'] as $item) {
        if (!is_array($item) || empty($item['is_streamable']) || empty($item['stream']['url'])) continue;
        $tDur = (int)($item['duration'] ?? 0);
        if ($duration > 0 && $tDur > 0 && abs($tDur - $duration) > 35) continue;

        $hay = mb_strtolower(trim((string)($item['title'] ?? '') . ' ' . (string)($item['user']['name'] ?? '')));
        $score = 0;
        foreach ($titleWords as $w) {
            if (mb_strpos($hay, $w) !== false) $score += 3;
        }
        foreach ($artistWords as $w) {
            if (mb_strpos($hay, $w) !== false) $score += 2;
        }
        if ($titleWords && $score < 3) continue;
        if ($score > $bestScore) {
            $bestScore = $score;
            $best = $item;
        }
    }
    if (!$best) return null;
    return [
        'url' => (string)$best['stream']['url'],
        'videoId' => '',
        'mime' => 'audio/mpeg',
        'ext' => 'mp3',
        'source' => 'audius',
    ];
}

function getSoundCloudClientId(): string {
    $ck = 'sc_cid_v1';
    $cached = cacheGet($ck);
    if (is_string($cached) && preg_match('/^[a-zA-Z0-9]{32}$/', $cached)) return $cached;

    [$st, $html] = httpGetRaw('https://soundcloud.com', 5);
    if ($st !== 200 || $html === '') return '';
    if (!preg_match_all('~https://a-v2\.sndcdn\.com/assets/[^"]+\.js~', $html, $m)) return '';
    $scripts = array_slice($m[0], -5);
    foreach (array_reverse($scripts) as $sUrl) {
        [$jsSt, $js] = httpGetRaw($sUrl, 5);
        if ($jsSt === 200 && preg_match('/client_id:"([a-zA-Z0-9]{32})"/', $js, $cm)) {
            cacheSet($ck, $cm[1], 86400);
            return $cm[1];
        }
    }
    return '';
}

function resolveViaSoundCloud(string $title, string $artist, int $duration = 0): ?array {
    $cid = getSoundCloudClientId();
    if ($cid === '') return null;

    $cleanTitle = trim(preg_replace('/\([^)]*\)|\[[^\]]*\]/', '', $title) ?? $title);
    $q = trim($artist . ' ' . $cleanTitle);
    if ($q === '') return null;

    $searchUrl = 'https://api-v2.soundcloud.com/search/tracks?limit=8&q=' . rawurlencode($q) . '&client_id=' . $cid;
    $data = httpGetJson($searchUrl, 5);
    if (!$data || empty($data['collection']) || !is_array($data['collection'])) return null;

    $titleWords = array_values(array_filter(preg_split('/\s+/u', mb_strtolower($cleanTitle)) ?: [], static function ($w) {
        return mb_strlen($w) >= 3;
    }));
    $artistWords = array_values(array_filter(preg_split('/\s+/u', mb_strtolower($artist)) ?: [], static function ($w) {
        return mb_strlen($w) >= 3;
    }));
    $titleLower = mb_strtolower($title);
    $noiseWords = ['remix', 'pancad', 'slowed', 'sped up', 'karaoke', 'cover', 'instrumental', '8d'];

    $best = null;
    $bestScore = -999;
    foreach ($data['collection'] as $item) {
        if (!is_array($item) || ($item['policy'] ?? '') !== 'ALLOW') continue;
        $durSec = (int)round(((int)($item['duration'] ?? 0)) / 1000);
        if ($durSec < 45) continue;
        if ($duration > 0 && abs($durSec - $duration) > 45) continue;
        $trans = $item['media']['transcodings'] ?? [];
        if (!$trans) continue;

        $hay = mb_strtolower(trim((string)($item['title'] ?? '') . ' ' . (string)($item['user']['username'] ?? '')));
        $score = 0;
        foreach ($titleWords as $w) {
            if (mb_strpos($hay, $w) !== false) $score += 4;
        }
        foreach ($artistWords as $w) {
            if (mb_strpos($hay, $w) !== false) $score += 3;
        }
        if ($titleWords && $score < 4) continue;
        foreach ($noiseWords as $nw) {
            if (mb_strpos($hay, $nw) !== false && mb_strpos($titleLower, $nw) === false) $score -= 5;
        }
        if ($duration > 0) {
            $score -= (int)floor(abs($durSec - $duration) / 10);
        }
        if ($score > $bestScore) {
            $bestScore = $score;
            $best = $item;
        }
    }
    if (!$best) return null;

    $chosenTr = null;
    $transcodings = $best['media']['transcodings'] ?? [];
    foreach ($transcodings as $tr) {
        if (($tr['format']['protocol'] ?? '') === 'progressive') {
            $chosenTr = $tr;
            break;
        }
    }
    if (!$chosenTr) $chosenTr = $transcodings[0] ?? null;
    if (!$chosenTr || empty($chosenTr['url'])) return null;

    $resolved = httpGetJson((string)$chosenTr['url'] . '?client_id=' . $cid, 4);
    $streamUrl = trim((string)($resolved['url'] ?? ''));
    if ($streamUrl === '' || !filter_var($streamUrl, FILTER_VALIDATE_URL)) return null;

    $isHls = (($chosenTr['format']['protocol'] ?? '') === 'hls');
    return [
        'url' => $streamUrl,
        'videoId' => '',
        'mime' => $isHls ? 'application/vnd.apple.mpegurl' : 'audio/mpeg',
        'ext' => $isHls ? 'm3u8' : 'mp3',
        'isHls' => $isHls,
        'source' => 'soundcloud',
    ];
}

function resolveAudioUrl(string $title, string $artist, int $duration = 0, string $videoId = ''): ?array {
    $ck = 'aud4:' . md5(mb_strtolower($title . '|' . $artist));
    $cached = cacheGet($ck);
    if (is_array($cached) && !empty($cached['url'])) return $cached;

    // 1) Audius API (MP3 direto, rápido, zero bloqueio e toca em 2o plano)
    $audius = resolveViaAudius($title, $artist, $duration);
    if ($audius) {
        cacheSet($ck, $audius, 1800);
        return $audius;
    }

    // 2) SoundCloud API v2 (MP3 progressive ou HLS AAC 160kbps, zero bloqueio e toca em 2o plano)
    $sc = resolveViaSoundCloud($title, $artist, $duration);
    if ($sc) {
        cacheSet($ck, $sc, 1200);
        return $sc;
    }

    // 3) Fallback rápido para YouTube (apenas 1 tentativa yt-dlp curta se houver videoId)
    $videoId = resolveVideoIdForTrack($title, $artist, $videoId);
    if ($videoId !== '') {
        $ytUrl = 'https://www.youtube.com/watch?v=' . $videoId;
        $cmd = 'HOME=/tmp yt-dlp --socket-timeout 3 --no-cache-dir --no-playlist --no-warnings --extractor-args "youtube:player_client=android_vr" -f "bestaudio[ext=m4a]/bestaudio" -g ' . escapeshellarg($ytUrl) . ' 2>/dev/null';
        $out = [];
        $code = 0;
        @exec($cmd, $out, $code);
        $streamUrl = trim((string)($out[0] ?? ''));
        if ($code === 0 && filter_var($streamUrl, FILTER_VALIDATE_URL)) {
            $res = ['url' => $streamUrl, 'videoId' => $videoId, 'mime' => 'audio/mp4', 'ext' => 'm4a', 'isHls' => false];
            cacheSet($ck, $res, 3600);
            return $res;
        }
        cacheSet('yt_vid:' . md5(mb_strtolower($title . '|' . $artist)), $videoId, 3600);
    }

    return null;
}

if ($action === 'home') {
    $ck = 'home_feed_v2';
    $cached = cacheGet($ck);
    if (is_array($cached)) jsonOk($cached);

    $dzChart = httpGetJson('https://api.deezer.com/chart/0/tracks?limit=24', 8);
    $trending = !empty($dzChart['data']) && is_array($dzChart['data'])
        ? normalizeDeezerTracks($dzChart['data'])
        : searchTracks('Top Brasil 2026', 20);

    $dzArtists = httpGetJson('https://api.deezer.com/chart/0/artists?limit=16', 8);
    $topArtists = [];
    if (!empty($dzArtists['data']) && is_array($dzArtists['data'])) {
        foreach ($dzArtists['data'] as $a) {
            if (empty($a['id']) || empty($a['name'])) continue;
            $topArtists[] = [
                'id' => (string)$a['id'],
                'name' => (string)$a['name'],
                'picture' => (string)($a['picture_big'] ?? $a['picture_medium'] ?? ''),
            ];
        }
    }

    $genres = [
        ['id' => 'top-brasil', 'title' => 'Top 100 Brasil', 'query' => 'Top Brasil Hits', 'color' => '#10b981'],
        ['id' => 'sertanejo', 'title' => 'Sertanejo Universitário', 'query' => 'Sertanejo Universitario', 'color' => '#f59e0b'],
        ['id' => 'pop', 'title' => 'Pop Atual', 'query' => 'Pop Hits Brasil', 'color' => '#0ea5e9'],
        ['id' => 'rock', 'title' => 'Rock Clássico', 'query' => 'Classic Rock Hits', 'color' => '#ef4444'],
        ['id' => 'eletronica', 'title' => 'Eletrônica', 'query' => 'Electronic Dance Hits', 'color' => '#6366f1'],
        ['id' => 'funk', 'title' => 'Funk & Trap', 'query' => 'Funk Brasil Hits', 'color' => '#ec4899'],
        ['id' => 'gospel', 'title' => 'Gospel', 'query' => 'Louvor Gospel Brasil', 'color' => '#14b8a6'],
        ['id' => 'pagode', 'title' => 'Pagode & Samba', 'query' => 'Pagode Sucessos', 'color' => '#f97316'],
    ];

    $youtubeFeatured = searchYouTube('shows ao vivo sertanejo musica brasil', 10);

    $payload = [
        'trending' => $trending,
        'topArtists' => $topArtists,
        'genres' => $genres,
        'youtubeFeatured' => $youtubeFeatured,
    ];
    cacheSet($ck, $payload, 1800);
    jsonOk($payload);
}

if ($action === 'search') {
    $q = (string)($_GET['q'] ?? '');
    $tracks = searchTracks($q, 28);
    $videos = searchYouTube($q, 12);
    $artists = [];
    $albums = [];
    $dzArt = httpGetJson('https://api.deezer.com/search/artist?limit=8&q=' . rawurlencode($q), 6);
    if (!empty($dzArt['data']) && is_array($dzArt['data'])) {
        foreach ($dzArt['data'] as $a) {
            if (empty($a['id']) || empty($a['name'])) continue;
            $artists[] = [
                'id' => (string)$a['id'],
                'name' => (string)$a['name'],
                'picture' => (string)($a['picture_big'] ?? $a['picture_medium'] ?? ''),
                'fans' => (int)($a['nb_fan'] ?? 0),
            ];
        }
    }
    $dzAlb = httpGetJson('https://api.deezer.com/search/album?limit=10&q=' . rawurlencode($q), 6);
    if (!empty($dzAlb['data']) && is_array($dzAlb['data'])) {
        foreach ($dzAlb['data'] as $al) {
            if (empty($al['id']) || empty($al['title'])) continue;
            $albums[] = [
                'id' => (string)$al['id'],
                'title' => (string)$al['title'],
                'artist' => (string)($al['artist']['name'] ?? ''),
                'cover' => (string)($al['cover_big'] ?? $al['cover_medium'] ?? ''),
            ];
        }
    }
    jsonOk(['tracks' => $tracks, 'videos' => $videos, 'artists' => $artists, 'albums' => $albums]);
}

if ($action === 'artist') {
    $id = preg_replace('/[^0-9]/', '', (string)($_GET['id'] ?? ''));
    if ($id === '') jsonErr(422, 'Artista inválido.');
    $ck = 'dz_art:' . $id;
    $cached = cacheGet($ck);
    if (is_array($cached)) jsonOk($cached);

    $info = httpGetJson('https://api.deezer.com/artist/' . $id, 7);
    if (!$info || empty($info['name'])) jsonErr(404, 'Artista não encontrado.');
    $top = httpGetJson('https://api.deezer.com/artist/' . $id . '/top?limit=25', 7);
    $alb = httpGetJson('https://api.deezer.com/artist/' . $id . '/albums?limit=30', 7);

    $albums = [];
    foreach (($alb['data'] ?? []) as $al) {
        if (empty($al['id']) || empty($al['title'])) continue;
        $albums[] = [
            'id' => (string)$al['id'],
            'title' => (string)$al['title'],
            'artist' => (string)$info['name'],
            'cover' => (string)($al['cover_big'] ?? $al['cover_medium'] ?? ''),
            'releaseDate' => (string)($al['release_date'] ?? ''),
            'type' => (string)($al['record_type'] ?? 'album'),
        ];
    }

    $payload = [
        'artist' => [
            'id' => (string)$info['id'],
            'name' => (string)$info['name'],
            'picture' => (string)($info['picture_xl'] ?? $info['picture_big'] ?? ''),
            'fans' => (int)($info['nb_fan'] ?? 0),
        ],
        'topTracks' => normalizeDeezerTracks($top['data'] ?? []),
        'albums' => $albums,
    ];
    cacheSet($ck, $payload, 3600);
    jsonOk($payload);
}

if ($action === 'album') {
    $id = preg_replace('/[^0-9]/', '', (string)($_GET['id'] ?? ''));
    if ($id === '') jsonErr(422, 'Álbum inválido.');
    $ck = 'dz_alb:' . $id;
    $cached = cacheGet($ck);
    if (is_array($cached)) jsonOk($cached);

    $alb = httpGetJson('https://api.deezer.com/album/' . $id, 7);
    if (!$alb || empty($alb['title'])) jsonErr(404, 'Álbum não encontrado.');
    $cover = (string)($alb['cover_xl'] ?? $alb['cover_big'] ?? $alb['cover_medium'] ?? '');
    $tracks = [];
    foreach (($alb['tracks']['data'] ?? []) as $r) {
        if (empty($r['title'])) continue;
        $tracks[] = [
            'id' => 'dz_' . (string)($r['id'] ?? md5((string)$r['title'])),
            'title' => (string)$r['title'],
            'artist' => (string)($r['artist']['name'] ?? ($alb['artist']['name'] ?? 'Artista')),
            'album' => (string)$alb['title'],
            'cover' => $cover,
            'duration' => (int)($r['duration'] ?? 0),
            'source' => 'deezer',
        ];
    }

    $payload = [
        'album' => [
            'id' => (string)$alb['id'],
            'title' => (string)$alb['title'],
            'artist' => (string)($alb['artist']['name'] ?? ''),
            'cover' => $cover,
            'releaseDate' => (string)($alb['release_date'] ?? ''),
        ],
        'tracks' => $tracks,
    ];
    cacheSet($ck, $payload, 3600);
    jsonOk($payload);
}

if ($action === 'radios') {
    $tag = trim((string)($_GET['tag'] ?? ''));
    $q = trim((string)($_GET['q'] ?? ''));
    $stateFilter = trim((string)($_GET['state'] ?? ''));
    $ck = 'rad2:' . md5(mb_strtolower($tag . '|' . $q . '|' . $stateFilter));
    $cached = cacheGet($ck);
    if (is_array($cached)) jsonOk(['radios' => $cached]);

    $params = [
        'countrycode' => 'BR',
        'hidebroken' => 'true',
        'order' => 'votes',
        'reverse' => 'true',
        'limit' => 40,
    ];
    if ($tag !== '') $params['tag'] = $tag;
    if ($q !== '') $params['name'] = $q;
    if ($stateFilter !== '') $params['state'] = $stateFilter;

    $hosts = ['https://de1.api.radio-browser.info', 'https://nl1.api.radio-browser.info'];
    $rows = null;
    foreach ($hosts as $h) {
        $rows = httpGetJson($h . '/json/stations/search?' . http_build_query($params), 8);
        if (is_array($rows) && count($rows) > 0) break;
    }

    $radios = [];
    if (is_array($rows)) {
        foreach ($rows as $r) {
            $streamUrl = trim((string)($r['url_resolved'] ?? $r['url'] ?? ''));
            if ($streamUrl === '' || !preg_match('~^https?://~i', $streamUrl)) continue;
            if (!empty($r['hls'])) continue;
            $radios[] = [
                'id' => (string)($r['stationuuid'] ?? md5($streamUrl)),
                'name' => trim((string)($r['name'] ?? 'Rádio FM')),
                'streamUrl' => $streamUrl,
                'favicon' => trim((string)($r['favicon'] ?? '')),
                'state' => trim((string)($r['state'] ?? '')),
                'tags' => trim((string)($r['tags'] ?? '')),
                'codec' => trim((string)($r['codec'] ?? 'MP3')),
                'bitrate' => (int)($r['bitrate'] ?? 0),
            ];
        }
    }
    if ($radios) cacheSet($ck, $radios, 1800);
    jsonOk(['radios' => $radios]);
}

if ($action === 'radio_stream') {
    $url = trim((string)($_GET['url'] ?? ''));
    if (!preg_match('~^https?://~i', $url)) jsonErr(422, 'URL de rádio inválida.');
    $host = (string)parse_url($url, PHP_URL_HOST);
    if ($host === '' || preg_match('/^(localhost|127\.|10\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.)/i', $host)) {
        jsonErr(403, 'Host não permitido.');
    }

    $headers = [
        'User-Agent: Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/125.0.0.0 Safari/537.36',
        'Icy-MetaData: 0',
    ];
    if (!empty($_SERVER['HTTP_RANGE'])) {
        $headers[] = 'Range: ' . $_SERVER['HTTP_RANGE'];
    }

    $ch = curl_init($url);
    curl_setopt_array($ch, [
        CURLOPT_FOLLOWLOCATION => true,
        CURLOPT_MAXREDIRS => 5,
        CURLOPT_CONNECTTIMEOUT => 6,
        CURLOPT_TIMEOUT => 0,
        CURLOPT_SSL_VERIFYPEER => false,
        CURLOPT_SSL_VERIFYHOST => 0,
        CURLOPT_HTTPHEADER => $headers,
        CURLOPT_HEADERFUNCTION => static function ($ch, string $headerLine): int {
            $len = strlen($headerLine);
            $parts = explode(':', $headerLine, 2);
            if (count($parts) === 2) {
                $name = strtolower(trim($parts[0]));
                $val = trim($parts[1]);
                if (in_array($name, ['content-type', 'content-length', 'content-range', 'accept-ranges'], true)) {
                    header(ucwords($name, '-') . ': ' . $val);
                }
            } elseif (stripos($headerLine, 'HTTP/') === 0 && preg_match('/\s(200|206)\s/', $headerLine, $m)) {
                http_response_code((int)$m[1]);
            }
            return $len;
        },
        CURLOPT_WRITEFUNCTION => static function ($ch, string $chunk): int {
            echo $chunk;
            if (ob_get_level() > 0) @ob_flush();
            flush();
            return strlen($chunk);
        },
    ]);
    curl_exec($ch);
    curl_close($ch);
    exit;
}

if ($action === 'podcasts') {
    $q = trim((string)($_GET['q'] ?? ''));
    if ($q === '') $q = 'podcast brasil';
    $ck = 'pod:' . md5(mb_strtolower($q));
    $cached = cacheGet($ck);
    if (is_array($cached)) jsonOk(['podcasts' => $cached]);

    $url = 'https://itunes.apple.com/search?country=BR&media=podcast&limit=24&term=' . rawurlencode($q);
    $data = httpGetJson($url, 8);
    $podcasts = [];
    foreach (($data['results'] ?? []) as $r) {
        if (empty($r['collectionName']) || empty($r['feedUrl'])) continue;
        $podcasts[] = [
            'id' => (string)($r['collectionId'] ?? md5((string)$r['feedUrl'])),
            'title' => (string)$r['collectionName'],
            'author' => (string)($r['artistName'] ?? 'Podcast'),
            'cover' => (string)($r['artworkUrl600'] ?? $r['artworkUrl100'] ?? ''),
            'feedUrl' => (string)$r['feedUrl'],
            'genre' => (string)($r['primaryGenreName'] ?? 'Podcast'),
        ];
    }
    if ($podcasts) cacheSet($ck, $podcasts, 3600);
    jsonOk(['podcasts' => $podcasts]);
}

if ($action === 'podcast_episodes') {
    $feedUrl = trim((string)($_GET['feedUrl'] ?? ''));
    if (!preg_match('~^https?://~i', $feedUrl)) jsonErr(422, 'Feed inválido.');
    $host = (string)parse_url($feedUrl, PHP_URL_HOST);
    if ($host === '' || preg_match('/^(localhost|127\.|10\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.)/i', $host)) {
        jsonErr(403, 'Host não permitido.');
    }
    $ck = 'pod_ep:' . md5($feedUrl);
    $cached = cacheGet($ck);
    if (is_array($cached)) jsonOk(['episodes' => $cached]);

    [$st, $xmlStr] = httpGetRaw($feedUrl, 12);
    if ($st < 200 || $st >= 300 || $xmlStr === '') jsonErr(502, 'Não foi possível carregar os episódios.');

    $episodes = [];
    if (preg_match_all('~<item\b[^>]*>(.*?)</item>~is', $xmlStr, $matches)) {
        foreach (array_slice($matches[1], 0, 30) as $idx => $block) {
            $title = '';
            if (preg_match('~<title>(?:<!\[CDATA\[)?(.*?)(?:\]\]>)?</title>~is', $block, $mt)) {
                $title = html_entity_decode(trim($mt[1]), ENT_QUOTES | ENT_XML1, 'UTF-8');
            }
            $audioUrl = '';
            if (preg_match('~<enclosure[^>]+url=["\']([^"\']+)["\']~is', $block, $me)) {
                $audioUrl = html_entity_decode(trim($me[1]), ENT_QUOTES | ENT_XML1, 'UTF-8');
            }
            if ($title === '' || $audioUrl === '' || !preg_match('~^https?://~i', $audioUrl)) continue;
            $pubDate = '';
            if (preg_match('~<pubDate>(.*?)</pubDate>~is', $block, $mp)) {
                $ts = strtotime(trim($mp[1]));
                if ($ts) $pubDate = date('d/m/Y', $ts);
            }
            $episodes[] = [
                'id' => 'ep_' . $idx . '_' . substr(md5($audioUrl), 0, 8),
                'title' => $title,
                'audioUrl' => $audioUrl,
                'pubDate' => $pubDate,
            ];
        }
    }
    if ($episodes) cacheSet($ck, $episodes, 1800);
    jsonOk(['episodes' => $episodes]);
}

if ($action === 'genre') {
    $q = (string)($_GET['q'] ?? 'Top Brasil');
    jsonOk(['tracks' => searchTracks($q, 30)]);
}

if ($action === 'youtube') {
    $q = trim((string)($_GET['q'] ?? 'musicas mais tocadas brasil'));
    jsonOk(['videos' => searchYouTube($q, 20)]);
}

if ($action === 'lyrics') {
    $title = trim((string)($_GET['title'] ?? ''));
    $artist = trim((string)($_GET['artist'] ?? ''));
    if ($title === '') jsonErr(422, 'Informe o título da música.');

    $ck = 'lrc:' . md5(mb_strtolower($title . '|' . $artist));
    $cached = cacheGet($ck);
    if (is_array($cached)) jsonOk($cached);

    $url = 'https://lrclib.net/api/search?track_name=' . rawurlencode($title)
        . ($artist !== '' ? '&artist_name=' . rawurlencode($artist) : '');
    $rows = httpGetJson($url, 8);
    if (!$rows) {
        $rows = httpGetJson('https://lrclib.net/api/search?q=' . rawurlencode(trim($title . ' ' . $artist)), 8);
    }

    $synced = '';
    $plain = '';
    if (is_array($rows)) {
        foreach ($rows as $r) {
            if (!empty($r['syncedLyrics'])) {
                $synced = (string)$r['syncedLyrics'];
                $plain = (string)($r['plainLyrics'] ?? '');
                break;
            }
            if ($plain === '' && !empty($r['plainLyrics'])) {
                $plain = (string)$r['plainLyrics'];
            }
        }
    }
    $res = ['syncedLyrics' => $synced, 'plainLyrics' => $plain];
    cacheSet($ck, $res, 86400);
    jsonOk($res);
}

if ($action === 'resolve') {
    $title = trim((string)($_GET['title'] ?? ''));
    $artist = trim((string)($_GET['artist'] ?? ''));
    $duration = (int)($_GET['duration'] ?? 0);
    $resolved = resolveAudioUrl($title, $artist, $duration, trim((string)($_GET['videoId'] ?? '')));
    $videoId = $resolved['videoId'] ?? '';
    if (!$resolved && $videoId === '') {
        $cachedVid = cacheGet('yt_vid:' . md5(mb_strtolower($title . '|' . $artist)));
        $videoId = is_string($cachedVid) ? $cachedVid : resolveVideoIdForTrack($title, $artist, '');
    }
    $isHls = !empty($resolved['isHls']);
    $streamUrl = '';
    if ($resolved) {
        $streamUrl = $isHls
            ? ('/api/music.php?action=hls_proxy&url=' . rawurlencode((string)$resolved['url']))
            : ('/api/music.php?action=stream&title=' . rawurlencode($title) . '&artist=' . rawurlencode($artist) . '&duration=' . $duration);
    }
    jsonOk([
        'videoId' => $videoId,
        'hasStream' => (bool)$resolved,
        'isHls' => $isHls,
        'source' => (string)($resolved['source'] ?? 'youtube'),
        'streamUrl' => $streamUrl,
    ]);
}

if ($action === 'hls_proxy') {
    $url = trim((string)($_GET['url'] ?? ''));
    if (!preg_match('~^https://~i', $url)) jsonErr(422, 'URL HLS inválida.');
    $host = (string)parse_url($url, PHP_URL_HOST);
    if ($host === '' || !preg_match('/soundcloud\.|sndcdn\.com$/i', $host)) {
        jsonErr(403, 'Host HLS não autorizado.');
    }
    [$st, $m3u8] = httpGetRaw($url, 8);
    if ($st < 200 || $st >= 300 || $m3u8 === '') jsonErr(502, 'Playlist HLS indisponível.');

    $base = preg_replace('~[^/]+(\?.*)?$~', '', $url);
    $lines = preg_split("/\r?\n/", $m3u8) ?: [];
    $rewritten = [];
    foreach ($lines as $line) {
        $t = trim($line);
        if ($t === '' || $t[0] === '#') {
            $rewritten[] = preg_replace_callback('/URI="([^"]+)"/', static function ($m) use ($base) {
                $abs = preg_match('~^https?://~i', $m[1]) ? $m[1] : ($base . ltrim($m[1], '/'));
                return 'URI="/api/music.php?action=radio_stream&url=' . rawurlencode($abs) . '"';
            }, $line);
            continue;
        }
        $abs = preg_match('~^https?://~i', $t) ? $t : ($base . ltrim($t, '/'));
        $rewritten[] = '/api/music.php?action=radio_stream&url=' . rawurlencode($abs);
    }
    header('Content-Type: application/vnd.apple.mpegurl');
    header('Cache-Control: no-cache');
    echo implode("\n", $rewritten);
    exit;
}

if ($action === 'stream') {
    $title = trim((string)($_GET['title'] ?? ''));
    $artist = trim((string)($_GET['artist'] ?? ''));
    $duration = (int)($_GET['duration'] ?? 0);
    $videoId = trim((string)($_GET['videoId'] ?? ''));
    $mode = (string)($_GET['mode'] ?? 'proxy');
    $download = !empty($_GET['download']);

    $resolved = resolveAudioUrl($title, $artist, $duration, $videoId);
    if (!$resolved) jsonErr(404, 'Áudio completo não encontrado para esta faixa.');

    if ($mode === 'url') {
        jsonOk($resolved);
    }

    $targetUrl = $resolved['url'];
    $ua = (string)($resolved['ua'] ?? 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/125.0.0.0 Safari/537.36');
    $headers = [
        'User-Agent: ' . $ua,
    ];
    if (!empty($_SERVER['HTTP_RANGE'])) {
        $headers[] = 'Range: ' . $_SERVER['HTTP_RANGE'];
    }

    if ($download) {
        $safeName = preg_replace('/[^a-zA-Z0-9._ -]/', '', trim($artist . ' - ' . $title)) ?: 'musica';
        header('Content-Disposition: attachment; filename="' . $safeName . '.m4a"');
    }

    $ch = curl_init($targetUrl);
    curl_setopt_array($ch, [
        CURLOPT_HTTPHEADER => $headers,
        CURLOPT_FOLLOWLOCATION => true,
        CURLOPT_TIMEOUT => 0,
        CURLOPT_SSL_VERIFYPEER => true,
        CURLOPT_HEADERFUNCTION => static function ($ch, string $headerLine): int {
            $len = strlen($headerLine);
            $parts = explode(':', $headerLine, 2);
            if (count($parts) === 2) {
                $name = strtolower(trim($parts[0]));
                $val = trim($parts[1]);
                if (in_array($name, ['content-type', 'content-length', 'content-range', 'accept-ranges'], true)) {
                    header(ucwords($name, '-') . ': ' . $val);
                }
            } elseif (stripos($headerLine, 'HTTP/') === 0 && preg_match('/\s(200|206)\s/', $headerLine, $m)) {
                http_response_code((int)$m[1]);
            }
            return $len;
        },
        CURLOPT_WRITEFUNCTION => static function ($ch, string $chunk): int {
            echo $chunk;
            if (ob_get_level() > 0) @ob_flush();
            flush();
            return strlen($chunk);
        },
    ]);
    curl_exec($ch);
    curl_close($ch);
    exit;
}

jsonErr(400, 'Ação inválida.');
