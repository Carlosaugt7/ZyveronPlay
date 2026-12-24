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

function extractYoutubeItemsFromTree($node, array &$items, int $limit): void {
    if (!is_array($node) || count($items) >= $limit) return;
    if (isset($node['lockupViewModel'])) {
        $v = $node['lockupViewModel'];
        $id = (string)($v['contentId'] ?? '');
        $meta = $v['metadata']['lockupMetadataViewModel'] ?? [];
        if (preg_match('/^[a-zA-Z0-9_-]{11}$/D', $id) && isset($meta['title']['content']) && !isset($items[$id])) {
            $dur = '';
            $overlays = $v['contentImage']['thumbnailViewModel']['overlays'] ?? [];
            foreach ($overlays as $ov) {
                $badges = $ov['thumbnailOverlayBadgeViewModel']['thumbnailBadges'] ?? [];
                foreach ($badges as $b) {
                    $txt = trim((string)($b['thumbnailBadgeViewModel']['text'] ?? ''));
                    if ($txt !== '' && preg_match('/^\d+(:\d+){1,2}$/', $txt)) {
                        $dur = $txt;
                        break 2;
                    }
                }
            }
            $items[$id] = [
                'id' => $id,
                'title' => (string)$meta['title']['content'],
                'channel' => (string)($meta['metadata']['contentMetadataViewModel']['metadataRows'][0]['metadataParts'][0]['text']['content'] ?? 'YouTube'),
                'duration' => $dur,
                'views' => '',
                'thumbnail' => 'https://i.ytimg.com/vi/' . $id . '/hqdefault.jpg',
            ];
        }
        return;
    }
    if (isset($node['videoRenderer']) || isset($node['compactVideoRenderer']) || isset($node['videoWithContextRenderer'])) {
        $v = $node['videoRenderer'] ?? $node['compactVideoRenderer'] ?? $node['videoWithContextRenderer'];
        $id = (string)($v['videoId'] ?? '');
        $title = (string)($v['title']['runs'][0]['text'] ?? $v['title']['simpleText'] ?? $v['headline']['runs'][0]['text'] ?? $v['headline']['simpleText'] ?? '');
        if (preg_match('/^[a-zA-Z0-9_-]{11}$/D', $id) && $title !== '' && !isset($items[$id])) {
            $dur = (string)($v['lengthText']['simpleText'] ?? $v['lengthText']['runs'][0]['text'] ?? '');
            $chName = (string)(
                $v['ownerText']['runs'][0]['text']
                ?? $v['longBylineText']['runs'][0]['text']
                ?? $v['shortBylineText']['runs'][0]['text']
                ?? 'YouTube'
            );
            $items[$id] = [
                'id' => $id,
                'title' => $title,
                'channel' => $chName,
                'duration' => $dur,
                'views' => (string)($v['shortViewCountText']['simpleText'] ?? ''),
                'thumbnail' => 'https://i.ytimg.com/vi/' . $id . '/hqdefault.jpg',
            ];
        }
        return;
    }
    foreach ($node as $child) {
        if (is_array($child)) extractYoutubeItemsFromTree($child, $items, $limit);
    }
}

function searchYouTube(string $query, int $limit = 16): array {
    $query = trim($query);
    if ($query === '') return [];
    $ck = 'yt4:' . md5(mb_strtolower($query) . ':' . $limit);
    $cached = cacheGet($ck);
    if (is_array($cached) && count($cached) > 0) return $cached;

    $items = [];

    // Camada 1: API JSON oficial Innertube /youtubei/v1/search (não bloqueia em IP de VPS como o HTML /results)
    $innertubeClients = [
        [
            'name' => 'WEB',
            'version' => '2.20241120.01.00',
            'ua' => 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36',
        ],
        [
            'name' => 'IOS',
            'version' => '19.45.4',
            'ua' => 'com.google.ios.youtube/19.45.4 (iPhone16,2; U; CPU iOS 18_1_0 like Mac OS X;)',
        ],
    ];
    foreach ($innertubeClients as $ic) {
        if (count($items) >= 4) break;
        $payload = json_encode([
            'context' => [
                'client' => [
                    'clientName' => $ic['name'],
                    'clientVersion' => $ic['version'],
                    'hl' => 'pt',
                    'gl' => 'BR',
                ],
            ],
            'query' => $query,
            'params' => 'EgIQAQ==',
        ]);
        $ch = curl_init('https://www.youtube.com/youtubei/v1/search?prettyPrint=false');
        curl_setopt_array($ch, [
            CURLOPT_RETURNTRANSFER => true,
            CURLOPT_POST => true,
            CURLOPT_POSTFIELDS => $payload,
            CURLOPT_ENCODING => '',
            CURLOPT_CONNECTTIMEOUT => 3,
            CURLOPT_TIMEOUT => 5,
            CURLOPT_HTTPHEADER => [
                'Content-Type: application/json',
                'User-Agent: ' . $ic['ua'],
                'Origin: https://www.youtube.com',
                'Accept-Language: pt-BR,pt;q=0.9',
            ],
        ]);
        $raw = (string)curl_exec($ch);
        $code = (int)curl_getinfo($ch, CURLINFO_RESPONSE_CODE);
        curl_close($ch);
        if ($code === 200 && $raw !== '') {
            $json = json_decode($raw, true);
            if (is_array($json)) {
                extractYoutubeItemsFromTree($json['contents'] ?? $json, $items, $limit);
            }
        }
    }

    // Camada 2: HTML /results
    if (count($items) < 3) {
        $url = 'https://www.youtube.com/results?hl=pt&gl=BR&search_query=' . rawurlencode($query);
        $ch = curl_init($url);
        curl_setopt_array($ch, [
            CURLOPT_RETURNTRANSFER => true,
            CURLOPT_FOLLOWLOCATION => true,
            CURLOPT_ENCODING => '',
            CURLOPT_CONNECTTIMEOUT => 3,
            CURLOPT_TIMEOUT => 5,
            CURLOPT_HTTPHEADER => [
                'User-Agent: Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36',
                'Accept-Language: pt-BR,pt;q=0.9,en;q=0.8',
                'Cookie: SOCS=CAESEwgDEgk0ODE3Nzk3MjQaAmVuIAEaBgiA_LyaBg',
            ],
        ]);
        $html = (string)curl_exec($ch);
        $status = (int)curl_getinfo($ch, CURLINFO_RESPONSE_CODE);
        curl_close($ch);
        if ($status === 200 && $html !== '' && preg_match('/var\s+ytInitialData\s*=\s*(\{.+?\});\s*<\/script>/s', $html, $m)) {
            $json = json_decode($m[1], true);
            if (is_array($json)) {
                extractYoutubeItemsFromTree($json['contents'] ?? [], $items, $limit);
            }
        }
    }

    // Camada 3: Invidious Search APIs (substitui instâncias Piped desativadas)
    if (count($items) < 3) {
        $invSearchHosts = [
            'https://inv.nadeko.net/api/v1/search?type=video&region=BR&q=',
            'https://invidious.nerdvpn.de/api/v1/search?type=video&region=BR&q=',
            'https://yewtu.be/api/v1/search?type=video&region=BR&q=',
        ];
        foreach ($invSearchHosts as $ih) {
            $rows = httpGetJson($ih . rawurlencode($query), 4);
            if (!is_array($rows)) continue;
            foreach ($rows as $r) {
                if (count($items) >= $limit) break;
                if (!is_array($r)) continue;
                $id = (string)($r['videoId'] ?? '');
                $title = trim((string)($r['title'] ?? ''));
                if (!preg_match('/^[a-zA-Z0-9_-]{11}$/D', $id) || $title === '' || isset($items[$id])) continue;
                $durSec = (int)($r['lengthSeconds'] ?? 0);
                $durStr = $durSec > 0 ? sprintf('%d:%02d', intdiv($durSec, 60), $durSec % 60) : '';
                $items[$id] = [
                    'id' => $id,
                    'title' => $title,
                    'channel' => (string)($r['author'] ?? 'YouTube'),
                    'duration' => $durStr,
                    'views' => '',
                    'thumbnail' => 'https://i.ytimg.com/vi/' . $id . '/hqdefault.jpg',
                ];
            }
            if (count($items) >= 4) break;
        }
    }

    // Camada 4: yt-dlp flat search local
    if (count($items) === 0 && is_executable('/usr/local/bin/yt-dlp')) {
        $n = max(4, min(12, $limit));
        $cmd = 'HOME=/tmp /usr/local/bin/yt-dlp --socket-timeout 5 --no-cache-dir --flat-playlist --no-warnings --dump-json '
            . escapeshellarg('ytsearch' . $n . ':' . $query) . ' 2>/dev/null';
        $lines = [];
        $code = 1;
        @exec($cmd, $lines, $code);
        foreach ($lines as $ln) {
            if (count($items) >= $limit) break;
            $r = json_decode($ln, true);
            if (!is_array($r)) continue;
            $id = (string)($r['id'] ?? '');
            $title = trim((string)($r['title'] ?? ''));
            if (!preg_match('/^[a-zA-Z0-9_-]{11}$/D', $id) || $title === '' || isset($items[$id])) continue;
            $durSec = (int)round((float)($r['duration'] ?? 0));
            $items[$id] = [
                'id' => $id,
                'title' => $title,
                'channel' => (string)($r['uploader'] ?? $r['channel'] ?? 'YouTube'),
                'duration' => $durSec > 0 ? sprintf('%d:%02d', intdiv($durSec, 60), $durSec % 60) : '',
                'views' => '',
                'thumbnail' => 'https://i.ytimg.com/vi/' . $id . '/hqdefault.jpg',
            ];
        }
    }

    $items = array_values($items);
    if (count($items) > 0) cacheSet($ck, $items, 1800);
    return $items;
}

function resolveViaInnertube(string $videoId): ?array {
    $clients = [
        [
            'name' => 'ANDROID_VR',
            'version' => '1.60.19',
            'ua' => 'com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip',
            'androidSdk' => 32,
            'embed' => false,
        ],
        [
            'name' => 'IOS',
            'version' => '19.45.4',
            'ua' => 'com.google.ios.youtube/19.45.4 (iPhone16,2; U; CPU iOS 18_1_0 like Mac OS X;)',
            'androidSdk' => null,
            'embed' => false,
        ],
        [
            'name' => 'TVHTML5_SIMPLY_EMBEDDED_PLAYER',
            'version' => '2.0',
            'ua' => 'Mozilla/5.0 (SMART-TV; Linux; Tizen 6.5) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/85.0.4183.93 TV Safari/537.36',
            'androidSdk' => null,
            'embed' => true,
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
        $ctx = ['client' => $clientObj];
        if (!empty($c['embed'])) {
            $ctx['thirdParty'] = ['embedUrl' => 'https://www.youtube.com/'];
        }
        $payload = json_encode([
            'context' => $ctx,
            'videoId' => $videoId,
            'contentCheckOk' => true,
            'racyCheckOk' => true,
        ]);
        $ch = curl_init('https://www.youtube.com/youtubei/v1/player?prettyPrint=false');
        curl_setopt_array($ch, [
            CURLOPT_RETURNTRANSFER => true,
            CURLOPT_POST => true,
            CURLOPT_POSTFIELDS => $payload,
            CURLOPT_CONNECTTIMEOUT => 3,
            CURLOPT_TIMEOUT => 5,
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
        if (($data['playabilityStatus']['status'] ?? '') !== 'OK') continue;
        $sd = $data['streamingData'] ?? [];

        // 1) Melhor M4A/AAC nativo (maior bitrate)
        $bestM4a = null;
        $bestM4aBr = -1;
        // 2) Melhor Opus/WebM 160kbps (convertido em 0.6s via ffmpeg para MP3 192kbps!)
        $bestWebm = null;
        $bestWebmBr = -1;

        foreach (['adaptiveFormats', 'formats'] as $group) {
            foreach (($sd[$group] ?? []) as $fmt) {
                $url = (string)($fmt['url'] ?? '');
                if ($url === '') continue;
                $mime = strtolower((string)($fmt['mimeType'] ?? ''));
                $itag = (int)($fmt['itag'] ?? 0);
                $br = (int)($fmt['bitrate'] ?? $fmt['averageBitrate'] ?? 0);
                if (strpos($mime, 'audio/mp4') === 0 || $itag === 140 || $itag === 141) {
                    if ($br > $bestM4aBr) {
                        $bestM4aBr = $br;
                        $bestM4a = $url;
                    }
                } elseif (strpos($mime, 'audio/') === 0) {
                    if ($br > $bestWebmBr) {
                        $bestWebmBr = $br;
                        $bestWebm = $url;
                    }
                } elseif ($itag === 18 && $bestM4a === null && $bestWebm === null) {
                    $bestWebm = $url;
                }
            }
        }

        if ($bestM4a !== null) {
            return [
                'url' => $bestM4a,
                'videoId' => $videoId,
                'mime' => 'audio/mp4',
                'ext' => 'm4a',
                'isHls' => false,
                'needsFaststart' => true,
                'ua' => $c['ua'],
                'source' => 'youtube',
            ];
        }
        if ($bestWebm !== null && is_executable('/usr/bin/ffmpeg')) {
            return [
                'url' => $bestWebm,
                'videoId' => $videoId,
                'mime' => 'audio/mpeg',
                'ext' => 'mp3',
                'isHls' => false,
                'needsTranscode' => true,
                'ua' => $c['ua'],
                'source' => 'youtube',
            ];
        }
        $hlsUrl = trim((string)($sd['hlsManifestUrl'] ?? ''));
        if ($hlsUrl !== '' && is_executable('/usr/bin/ffmpeg')) {
            return [
                'url' => $hlsUrl,
                'videoId' => $videoId,
                'mime' => 'application/vnd.apple.mpegurl',
                'codecMime' => 'audio/mp4',
                'ext' => 'm3u8',
                'isHls' => true,
                'ua' => $c['ua'],
                'source' => 'youtube',
            ];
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
    $ck = 'sc_cid_v2';
    $cached = cacheGet($ck);
    if (is_string($cached) && preg_match('/^[a-zA-Z0-9]{32}$/', $cached)) return $cached;

    [$st, $html] = httpGetRaw('https://soundcloud.com', 6);
    if ($st !== 200 || $html === '') return '';
    if (!preg_match_all('~https://a-v2\.sndcdn\.com/assets/[^"\'>\s]+\.js~', $html, $m)) return '';
    $scripts = array_slice(array_values(array_unique($m[0])), -8);
    foreach (array_reverse($scripts) as $sUrl) {
        [$jsSt, $js] = httpGetRaw($sUrl, 5);
        if ($jsSt === 200 && preg_match('/["\']?client_id["\']?\s*:\s*["\']([a-zA-Z0-9]{32})["\']/', $js, $cm)) {
            cacheSet($ck, $cm[1], 86400);
            return $cm[1];
        }
    }
    return '';
}

function resolveViaSoundCloud(string $title, string $artist, int $duration = 0): ?array {
    $cid = getSoundCloudClientId();
    if ($cid === '') return null;
    $hasFfmpeg = is_executable('/usr/bin/ffmpeg');

    $cleanTitle = trim(preg_replace('/\([^)]*\)|\[[^\]]*\]/', '', $title) ?? $title);
    $baseTitle = trim(preg_replace('/\s+-\s+.*$/', '', $cleanTitle) ?? $cleanTitle);
    if ($baseTitle === '') $baseTitle = $cleanTitle;
    $primaryArtist = trim(preg_replace('/\s+(?:feat\.?|ft\.?|with|&|,|x)\s+.*$/iu', '', $artist) ?? $artist);

    $queries = array_values(array_unique(array_filter([
        trim($artist . ' ' . $cleanTitle),
        trim($primaryArtist . ' ' . $baseTitle),
    ])));
    if (!$queries) return null;

    $titleWords = array_values(array_filter(preg_split('/\s+/u', mb_strtolower($baseTitle)) ?: [], static function ($w) {
        return mb_strlen($w) >= 3;
    }));
    $artistWords = array_values(array_filter(preg_split('/\s+/u', mb_strtolower($primaryArtist !== '' ? $primaryArtist : $artist)) ?: [], static function ($w) {
        return mb_strlen($w) >= 3;
    }));
    $titleLower = mb_strtolower($title);
    $noiseWords = ['remix', 'pancad', 'slowed', 'sped up', 'karaoke', 'cover', 'instrumental', '8d'];

    $candidates = [];

    foreach ($queries as $qIdx => $q) {
        $searchUrl = 'https://api-v2.soundcloud.com/search/tracks?limit=20&q=' . rawurlencode($q) . '&client_id=' . $cid;
        $data = httpGetJson($searchUrl, 5);
        if (!$data || empty($data['collection']) || !is_array($data['collection'])) continue;

        $maxDurDiff = $qIdx === 0 ? 52 : 75;
        foreach ($data['collection'] as $item) {
            if (!is_array($item)) continue;
            $policy = strtoupper((string)($item['policy'] ?? 'ALLOW'));
            // Aceita tanto ALLOW quanto MONETIZE (faixas oficiais completas!); bloqueia SNIP (prévia 30s) e BLOCK
            if ($policy === 'SNIP' || $policy === 'BLOCK' || ($policy !== 'ALLOW' && $policy !== 'MONETIZE')) continue;
            $durSec = (int)round(((int)($item['duration'] ?? 0)) / 1000);
            $fullDurSec = (int)round(((int)($item['full_duration'] ?? ($item['duration'] ?? 0))) / 1000);
            if ($durSec < 45) continue;
            if ($fullDurSec > $durSec + 5) continue; // Descarta qualquer faixa truncada
            if ($duration > 0 && abs($durSec - $duration) > $maxDurDiff) continue;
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
                if (mb_strpos($hay, $nw) !== false && mb_strpos($titleLower, $nw) === false) $score -= 6;
            }
            if ($duration > 0) {
                $score -= (int)floor(abs($durSec - $duration) / 8);
            }
            $candidates[] = ['item' => $item, 'score' => $score];
        }
        if (count($candidates) >= 3) break;
    }
    if (!$candidates) return null;

    usort($candidates, static function (array $a, array $b): int {
        return $b['score'] <=> $a['score'];
    });

    foreach (array_slice($candidates, 0, 3) as $candEntry) {
        $best = $candEntry['item'];
        $chosenTr = null;
        $bestTrRank = 99;
        $transcodings = $best['media']['transcodings'] ?? [];
        foreach ($transcodings as $tr) {
            if (empty($tr['url']) || !empty($tr['snipped'])) continue;
            $proto = (string)($tr['format']['protocol'] ?? '');
            $mime = strtolower((string)($tr['format']['mime_type'] ?? ''));
            $rank = 99;
            if ($proto === 'progressive') {
                $rank = 1;
            } elseif ($proto === 'hls' && strpos($mime, 'audio/mpeg') !== false) {
                $rank = 2;
            } elseif ($hasFfmpeg && $proto === 'hls' && (strpos($mime, 'mp4') !== false || strpos($mime, 'aac') !== false)) {
                $rank = 3;
            } elseif ($hasFfmpeg && $proto === 'hls') {
                $rank = 4;
            }
            if ($rank < $bestTrRank) {
                $bestTrRank = $rank;
                $chosenTr = $tr;
            }
        }
        if (!$chosenTr || empty($chosenTr['url'])) continue;

        $sep = strpos((string)$chosenTr['url'], '?') !== false ? '&' : '?';
        $resolved = httpGetJson((string)$chosenTr['url'] . $sep . 'client_id=' . $cid, 4);
        $streamUrl = trim((string)($resolved['url'] ?? ''));
        if ($streamUrl === '' || !filter_var($streamUrl, FILTER_VALIDATE_URL)) continue;
        if (stripos($streamUrl, '/preview') !== false || stripos($streamUrl, 'preview=') !== false) continue;

        $isHls = (($chosenTr['format']['protocol'] ?? '') === 'hls');
        $rawFormatMime = strtolower((string)($chosenTr['format']['mime_type'] ?? 'audio/mpeg'));
        return [
            'url' => $streamUrl,
            'videoId' => '',
            'mime' => $isHls ? 'application/vnd.apple.mpegurl' : 'audio/mpeg',
            'codecMime' => $rawFormatMime,
            'ext' => $isHls ? 'm3u8' : 'mp3',
            'isHls' => $isHls,
            'source' => 'soundcloud',
        ];
    }
    return null;
}

function resolveViaSaavn(string $title, string $artist, int $duration = 0): ?array {
    $cleanTitle = trim(preg_replace('/\s*[\(\[][^)\]]*(?:remaster|deluxe|version|edition|bonus|mono|stereo|explicit|clean|soundtrack|from\s)[^)\]]*[\)\]]/iu', '', $title) ?? $title);
    if ($cleanTitle === '') $cleanTitle = $title;
    $primaryArtist = trim(preg_replace('/\s+(?:feat\.?|ft\.?|with|&|,)\s+.*$/iu', '', $artist) ?? $artist);
    $q = trim($primaryArtist . ' ' . $cleanTitle);
    if ($q === '') return null;

    $titleWords = array_values(array_filter(preg_split('/\s+/u', mb_strtolower($cleanTitle)) ?: [], static function ($w) {
        return mb_strlen($w) >= 3;
    }));
    $artistWords = array_values(array_filter(preg_split('/\s+/u', mb_strtolower($primaryArtist !== '' ? $primaryArtist : $artist)) ?: [], static function ($w) {
        return mb_strlen($w) >= 3;
    }));

    $apis = [
        'https://saavn.dev/api/search/songs?limit=8&query=',
        'https://jiosaavn-api-privatecvc2.vercel.app/search/songs?limit=8&query=',
    ];
    foreach ($apis as $base) {
        $d = httpGetJson($base . rawurlencode($q), 4);
        $rows = $d['data']['results'] ?? null;
        if (!is_array($rows) || !$rows) continue;

        $bestUrl = '';
        $bestScore = -1;
        foreach ($rows as $r) {
            if (!is_array($r)) continue;
            $rDur = (int)($r['duration'] ?? 0);
            if ($rDur > 0 && $rDur < 45) continue;
            if ($duration > 0 && $rDur > 0 && abs($rDur - $duration) > 35) continue;

            $rName = html_entity_decode((string)($r['name'] ?? $r['title'] ?? ''), ENT_QUOTES | ENT_HTML5, 'UTF-8');
            $rArtists = (string)($r['primaryArtists'] ?? '');
            if ($rArtists === '' && !empty($r['artists']['primary']) && is_array($r['artists']['primary'])) {
                $rArtists = implode(' ', array_map(static function ($a) {
                    return (string)($a['name'] ?? '');
                }, $r['artists']['primary']));
            }
            $hay = mb_strtolower($rName . ' ' . $rArtists);
            $titleHits = 0;
            foreach ($titleWords as $w) {
                if (mb_strpos($hay, $w) !== false) $titleHits++;
            }
            if ($titleWords && $titleHits === 0) continue;
            $artistHits = 0;
            foreach ($artistWords as $w) {
                if (mb_strpos($hay, $w) !== false) $artistHits++;
            }
            if ($artistWords && $artistHits === 0) continue;

            $dlList = $r['downloadUrl'] ?? $r['download_url'] ?? [];
            if (!is_array($dlList) || !$dlList) continue;
            $pickedUrl = '';
            foreach (array_reverse($dlList) as $dl) {
                $u = trim((string)($dl['url'] ?? $dl['link'] ?? ''));
                if ($u !== '' && filter_var($u, FILTER_VALIDATE_URL)) {
                    $pickedUrl = $u;
                    break;
                }
            }
            if ($pickedUrl === '') continue;

            $score = ($titleHits * 5) + ($artistHits * 4);
            if ($duration > 0 && $rDur > 0) {
                $score -= (int)floor(abs($rDur - $duration) / 6);
            }
            if ($score > $bestScore) {
                $bestScore = $score;
                $bestUrl = $pickedUrl;
            }
        }
        if ($bestUrl !== '') {
            return [
                'url' => $bestUrl,
                'videoId' => '',
                'mime' => 'audio/mp4',
                'ext' => 'm4a',
                'isHls' => false,
                'needsFaststart' => true,
                'source' => 'saavn',
            ];
        }
    }
    return null;
}

function findExistingMaterializedAudio(string $cacheKey, int $expectedDuration = 0): ?array {
    $dir = '/tmp/zm_audio_cache';
    $minBytes = $expectedDuration >= 90 ? 450000 : 24576;
    foreach (['m4a' => 'audio/mp4', 'mp3' => 'audio/mpeg'] as $ext => $mime) {
        $baseName = 'aud_' . $cacheKey . '.' . $ext;
        $finalPath = $dir . '/' . $baseName;
        if (is_file($finalPath) && filesize($finalPath) > $minBytes) {
            @touch($finalPath);
            return [
                'path' => $finalPath,
                'internalUri' => '/_internal_audio/' . $baseName,
                'mime' => $mime,
                'ext' => $ext,
            ];
        }
    }
    return null;
}

function purgeMaterializedAudio(string $cacheKey): void {
    $dir = '/tmp/zm_audio_cache';
    foreach (['m4a', 'mp3'] as $ext) {
        @unlink($dir . '/aud_' . $cacheKey . '.' . $ext);
    }
}

function materializeAudioCacheFile(array $resolved, string $cacheKey, int $expectedDuration = 0): ?array {
    $dir = '/tmp/zm_audio_cache';
    if (!is_dir($dir) && !@mkdir($dir, 0775, true)) return null;

    // Limpeza rápida de arquivos antigos (> 45 min) sem custo perceptível
    if (mt_rand(1, 8) === 1) {
        $now = time();
        foreach (glob($dir . '/aud_*') ?: [] as $old) {
            if (@filemtime($old) < $now - 2700) @unlink($old);
        }
    }

    $minBytes = $expectedDuration >= 90 ? 450000 : 24576;
    $isHls = !empty($resolved['isHls']);
    $needsTranscode = !empty($resolved['needsTranscode']);
    $needsFaststart = !empty($resolved['needsFaststart']);
    $rawExt = strtolower((string)($resolved['ext'] ?? 'mp3'));
    $hasFfmpeg = is_executable('/usr/bin/ffmpeg');

    if ($isHls || $needsTranscode || in_array($rawExt, ['webm', 'opus', 'ogg'], true)) {
        $finalExt = 'mp3';
        $finalMime = 'audio/mpeg';
    } elseif ($rawExt === 'm4a') {
        $finalExt = 'm4a';
        $finalMime = 'audio/mp4';
    } else {
        $finalExt = 'mp3';
        $finalMime = 'audio/mpeg';
    }

    $baseName = 'aud_' . $cacheKey . '.' . $finalExt;
    $finalPath = $dir . '/' . $baseName;

    if (is_file($finalPath) && filesize($finalPath) > $minBytes) {
        @touch($finalPath);
        return [
            'path' => $finalPath,
            'internalUri' => '/_internal_audio/' . $baseName,
            'mime' => $finalMime,
            'ext' => $finalExt,
        ];
    }

    $lockFp = @fopen($dir . '/aud_' . $cacheKey . '.lock', 'c');
    if ($lockFp) {
        @flock($lockFp, LOCK_EX);
        clearstatcache(true, $finalPath);
        if (is_file($finalPath) && filesize($finalPath) > $minBytes) {
            @flock($lockFp, LOCK_UN);
            @fclose($lockFp);
            return [
                'path' => $finalPath,
                'internalUri' => '/_internal_audio/' . $baseName,
                'mime' => $finalMime,
                'ext' => $finalExt,
            ];
        }
    }

    $partPath = $finalPath . '.' . getmypid() . '.part';
    $rawPart = $finalPath . '.' . getmypid() . '.raw';
    $targetUrl = (string)($resolved['url'] ?? '');
    $ua = (string)($resolved['ua'] ?? 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/128.0.0.0 Safari/537.36');
    $ok = false;

    if ($isHls) {
        $codecMime = strtolower((string)($resolved['codecMime'] ?? ''));
        if ($hasFfmpeg) {
            if (strpos($codecMime, 'audio/mpeg') !== false) {
                $cmd = '/usr/bin/ffmpeg -nostdin -y -loglevel error -user_agent ' . escapeshellarg($ua)
                    . ' -i ' . escapeshellarg($targetUrl)
                    . ' -vn -c:a copy -f mp3 ' . escapeshellarg($partPath) . ' 2>/dev/null';
                $code = 1;
                $out = [];
                @exec($cmd, $out, $code);
                if ($code === 0 && is_file($partPath) && filesize($partPath) > $minBytes) {
                    $ok = true;
                }
            }
            if (!$ok) {
                $cmd = '/usr/bin/ffmpeg -nostdin -y -loglevel error -user_agent ' . escapeshellarg($ua)
                    . ' -i ' . escapeshellarg($targetUrl)
                    . ' -vn -c:a libmp3lame -b:a 192k -ar 44100 -f mp3 ' . escapeshellarg($partPath) . ' 2>/dev/null';
                $code = 1;
                $out = [];
                @exec($cmd, $out, $code);
                if ($code === 0 && is_file($partPath) && filesize($partPath) > $minBytes) {
                    $ok = true;
                }
            }
        }
        if (!$ok && strpos($codecMime, 'audio/mpeg') !== false) {
            [$st, $m3u8] = httpGetRaw($targetUrl, 8);
            if ($st >= 200 && $st < 300 && $m3u8 !== '') {
                $base = preg_replace('~[^/]+(\?.*)?$~', '', $targetUrl);
                $segUrls = [];
                foreach (preg_split("/\r?\n/", $m3u8) ?: [] as $ln) {
                    $t = trim($ln);
                    if ($t === '' || $t[0] === '#') continue;
                    $segUrls[] = preg_match('~^https?://~i', $t) ? $t : ($base . ltrim($t, '/'));
                }
                if ($segUrls) {
                    $outFp = @fopen($partPath, 'wb');
                    if ($outFp) {
                        foreach ($segUrls as $sUrl) {
                            [$sSt, $sBytes] = httpGetRaw($sUrl, 8);
                            if ($sSt >= 200 && $sSt < 300 && $sBytes !== '') {
                                fwrite($outFp, $sBytes);
                            }
                        }
                        fclose($outFp);
                        if (is_file($partPath) && filesize($partPath) > $minBytes) {
                            $ok = true;
                        }
                    }
                }
            }
        }
    } else {
        $downloadTarget = ($needsTranscode || ($needsFaststart && $hasFfmpeg)) ? $rawPart : $partPath;
        $fp = @fopen($downloadTarget, 'wb');
        $dlOk = false;
        if ($fp) {
            $ch = curl_init($targetUrl);
            curl_setopt_array($ch, [
                CURLOPT_FILE => $fp,
                CURLOPT_FOLLOWLOCATION => true,
                CURLOPT_MAXREDIRS => 8,
                CURLOPT_CONNECTTIMEOUT => 5,
                CURLOPT_TIMEOUT => 22,
                CURLOPT_SSL_VERIFYPEER => true,
                CURLOPT_HTTPHEADER => ['User-Agent: ' . $ua],
                CURLOPT_NOPROGRESS => false,
                CURLOPT_PROGRESSFUNCTION => static function ($res, $dltotal, $dlnow): int {
                    // Shows longos (> 27 MB) abortam cache em disco e entram em streaming direto HTTP Range em < 1s
                    return ($dltotal > 28311552 || $dlnow > 28311552) ? 1 : 0;
                },
            ]);
            curl_exec($ch);
            $httpCode = (int)curl_getinfo($ch, CURLINFO_RESPONSE_CODE);
            curl_close($ch);
            fclose($fp);
            if ($httpCode >= 200 && $httpCode < 300 && is_file($downloadTarget) && filesize($downloadTarget) > $minBytes) {
                $head = (string)@file_get_contents($downloadTarget, false, null, 0, 16);
                if ($head !== '' && $head[0] !== '<' && $head[0] !== '{') {
                    $dlOk = true;
                }
            }
        }

        if ($dlOk) {
            if ($needsTranscode) {
                if ($hasFfmpeg) {
                    $cmd = '/usr/bin/ffmpeg -nostdin -y -loglevel error -i ' . escapeshellarg($rawPart)
                        . ' -vn -c:a libmp3lame -b:a 192k -ar 44100 -f mp3 ' . escapeshellarg($partPath) . ' 2>/dev/null';
                    $code = 1;
                    $out = [];
                    @exec($cmd, $out, $code);
                    if ($code === 0 && is_file($partPath) && filesize($partPath) > $minBytes) {
                        $ok = true;
                    }
                }
            } elseif ($needsFaststart && $hasFfmpeg && $finalExt === 'm4a') {
                // Remuxa DASH fMP4 do YouTube para M4A progressivo Apple/Android (+faststart, 0% perda de qualidade!)
                $cmd = '/usr/bin/ffmpeg -nostdin -y -loglevel error -i ' . escapeshellarg($rawPart)
                    . ' -vn -c:a copy -movflags +faststart -f ipod ' . escapeshellarg($partPath) . ' 2>/dev/null';
                $code = 1;
                $out = [];
                @exec($cmd, $out, $code);
                if ($code === 0 && is_file($partPath) && filesize($partPath) > $minBytes) {
                    $ok = true;
                } else {
                    @rename($rawPart, $partPath);
                    $ok = is_file($partPath) && filesize($partPath) > $minBytes;
                }
            } else {
                $ok = true;
            }
        }
        @unlink($rawPart);
    }

    if ($ok) {
        @rename($partPath, $finalPath);
    } else {
        @unlink($partPath);
    }

    if ($lockFp) {
        @flock($lockFp, LOCK_UN);
        @fclose($lockFp);
        @unlink($dir . '/aud_' . $cacheKey . '.lock');
    }

    if ($ok && is_file($finalPath) && filesize($finalPath) > $minBytes) {
        return [
            'path' => $finalPath,
            'internalUri' => '/_internal_audio/' . $baseName,
            'mime' => $finalMime,
            'ext' => $finalExt,
        ];
    }
    return null;
}

function parseClockDuration(string $s): int {
    $s = trim($s);
    if ($s === '' || !preg_match('/^\d+(:\d+){1,2}$/', $s)) return 0;
    $p = array_map('intval', explode(':', $s));
    if (count($p) === 2) return $p[0] * 60 + $p[1];
    return $p[0] * 3600 + $p[1] * 60 + $p[2];
}

function resolveViaInvidious(string $videoId): ?array {
    $hosts = [
        'https://inv.nadeko.net',
        'https://invidious.nerdvpn.de',
        'https://yewtu.be',
    ];
    $hasFfmpeg = is_executable('/usr/bin/ffmpeg');
    foreach ($hosts as $h) {
        // local=true faz o servidor Invidious intermediar o stream pelo próprio IP dele (evita bloqueio de IP de datacenter!)
        $d = httpGetJson($h . '/api/v1/videos/' . rawurlencode($videoId) . '?local=true', 4);
        if (!$d || empty($d['adaptiveFormats']) || !is_array($d['adaptiveFormats'])) continue;
        $bestM4a = null;
        $bestM4aBr = -1;
        $bestWebm = null;
        $bestWebmBr = -1;
        foreach ($d['adaptiveFormats'] as $a) {
            $url = trim((string)($a['url'] ?? ''));
            if ($url === '') continue;
            if ($url[0] === '/') $url = $h . $url;
            $type = strtolower((string)($a['type'] ?? ''));
            $br = (int)($a['bitrate'] ?? 0);
            if (strpos($type, 'audio/mp4') === 0) {
                if ($br > $bestM4aBr) {
                    $bestM4aBr = $br;
                    $bestM4a = $url;
                }
            } elseif ($hasFfmpeg && strpos($type, 'audio/') === 0) {
                if ($br > $bestWebmBr) {
                    $bestWebmBr = $br;
                    $bestWebm = $url;
                }
            }
        }
        if ($bestM4a) {
            return ['url' => $bestM4a, 'videoId' => $videoId, 'mime' => 'audio/mp4', 'ext' => 'm4a', 'isHls' => false, 'needsFaststart' => true, 'source' => 'invidious'];
        }
        if ($bestWebm) {
            return ['url' => $bestWebm, 'videoId' => $videoId, 'mime' => 'audio/mpeg', 'ext' => 'mp3', 'isHls' => false, 'needsTranscode' => true, 'source' => 'invidious'];
        }
    }
    return null;
}

function resolveViaYtDlpSingle(string $vid): ?array {
    if (!is_executable('/usr/local/bin/yt-dlp') && !is_executable('/usr/bin/yt-dlp')) return null;
    $bin = is_executable('/usr/local/bin/yt-dlp') ? '/usr/local/bin/yt-dlp' : 'yt-dlp';
    $ytUrl = 'https://www.youtube.com/watch?v=' . $vid;
    $cmd = 'HOME=/tmp ' . $bin . ' --socket-timeout 5 --no-cache-dir --no-playlist --no-warnings'
        . ' --extractor-args "youtube:player_client=android_vr,ios,tv_embedded"'
        . ' -f "bestaudio[ext=m4a]/bestaudio" -g ' . escapeshellarg($ytUrl) . ' 2>/dev/null';
    $out = [];
    $code = 1;
    @exec($cmd, $out, $code);
    $streamUrl = trim((string)($out[0] ?? ''));
    if ($code !== 0 || !filter_var($streamUrl, FILTER_VALIDATE_URL)) return null;

    if (stripos($streamUrl, '.m3u8') !== false || stripos($streamUrl, '/manifest/') !== false) {
        return ['url' => $streamUrl, 'videoId' => $vid, 'mime' => 'application/vnd.apple.mpegurl', 'codecMime' => 'audio/mp4', 'ext' => 'm3u8', 'isHls' => true, 'source' => 'youtube'];
    }
    $isM4a = stripos($streamUrl, 'audio%2Fmp4') !== false || stripos($streamUrl, 'audio/mp4') !== false || stripos($streamUrl, 'itag=140') !== false || stripos($streamUrl, '/itag/140/') !== false;
    if ($isM4a) {
        return ['url' => $streamUrl, 'videoId' => $vid, 'mime' => 'audio/mp4', 'ext' => 'm4a', 'isHls' => false, 'needsFaststart' => true, 'source' => 'youtube'];
    }
    return ['url' => $streamUrl, 'videoId' => $vid, 'mime' => 'audio/mpeg', 'ext' => 'mp3', 'isHls' => false, 'needsTranscode' => true, 'source' => 'youtube'];
}

function collectYouTubeCandidatesForTrack(string $title, string $artist, int $duration, string $videoId = ''): array {
    if ($videoId !== '') {
        $cleanId = preg_replace('/[^a-zA-Z0-9_-]/', '', $videoId) ?: '';
        return $cleanId !== '' ? [$cleanId] : [];
    }
    $baseTitle = trim(preg_replace('/\s*[\(\[][^)\]]*(?:remaster|deluxe|version|edition|bonus|mono|stereo|explicit|clean|soundtrack|from\s)[^)\]]*[\)\]]/iu', '', $title) ?? $title);
    if ($baseTitle === '') $baseTitle = $title;
    $primaryArtist = trim(preg_replace('/\s+(?:feat\.?|ft\.?|with)\s+.*$/iu', '', $artist) ?? $artist);
    if ($primaryArtist === '') $primaryArtist = $artist;

    $found = searchYouTube(trim($primaryArtist . ' ' . $baseTitle . ' official audio'), 10);
    if (count($found) < 3) {
        $more = searchYouTube(trim($artist . ' ' . $title), 8);
        foreach ($more as $m) $found[] = $m;
    }

    $titleLower = mb_strtolower($title);
    $artistLower = mb_strtolower($primaryArtist);
    $maxDiff = $duration > 0 ? max(30, (int)round($duration * 0.24)) : 0;
    $scored = [];
    $seen = [];

    foreach ($found as $idx => $v) {
        $vid = (string)($v['id'] ?? '');
        if ($vid === '' || isset($seen[$vid])) continue;
        $seen[$vid] = true;

        $d = parseClockDuration((string)($v['duration'] ?? ''));
        if ($duration > 0 && $d > 0 && abs($d - $duration) > $maxDiff) continue;
        if ($d > 1200) continue; // Ignora compilações/álbuns inteiros (>20min)

        $vTitle = mb_strtolower((string)($v['title'] ?? ''));
        $vChan = mb_strtolower((string)($v['channel'] ?? ''));
        $hay = $vTitle . ' ' . $vChan;

        $bad = false;
        foreach (['karaoke', 'karaokê', 'cover', 'sped up', 'slowed', '8d', 'nightcore', 'reaction', 'tutorial', 'instrumental', 'ao vivo completo'] as $w) {
            if (mb_strpos($hay, $w) !== false && mb_strpos($titleLower, $w) === false) {
                $bad = true;
                break;
            }
        }
        if ($bad) continue;

        $score = 50 - ($idx * 2);
        if (mb_strpos($vChan, 'topic') !== false) $score += 35; // Áudio oficial de gravadora ("- Topic")
        if (mb_strpos($vChan, 'vevo') !== false || mb_strpos($hay, 'official audio') !== false) $score += 25;
        if ($artistLower !== '' && (mb_strpos($vChan, $artistLower) !== false || mb_strpos($vTitle, $artistLower) !== false)) $score += 18;
        if ($duration > 0 && $d > 0) {
            $score -= (int)floor(abs($d - $duration) / 4);
        }
        $scored[] = ['id' => $vid, 'score' => $score];
    }

    usort($scored, static function (array $a, array $b): int {
        return $b['score'] <=> $a['score'];
    });

    return array_slice(array_column($scored, 'id'), 0, 3);
}

function resolveViaYouTubeFull(string $title, string $artist, int $duration, string $videoId = ''): ?array {
    $candidates = collectYouTubeCandidatesForTrack($title, $artist, $duration, $videoId);
    foreach ($candidates as $vid) {
        $r = resolveViaInvidious($vid);
        if ($r) return $r;
        $r = resolveViaInnertube($vid);
        if ($r) return $r;
        $r = resolveViaYtDlpSingle($vid);
        if ($r) return $r;
    }
    return null;
}

function resolveAudioUrl(string $title, string $artist, int $duration = 0, string $videoId = '', bool $forceFresh = false): ?array {
    $idPart = $videoId !== '' ? ('vid:' . $videoId) : mb_strtolower($title . '|' . $artist);
    $ck = 'aud8:' . md5($idPart);
    $negKey = 'aud8neg:' . md5($idPart);
    if (!$forceFresh) {
        $cached = cacheGet($ck);
        if (is_array($cached) && !empty($cached['url'])) return $cached;
        if (cacheGet($negKey)) return null;
    }

    if ($videoId !== '') {
        $yt = resolveViaYouTubeFull($title, $artist, $duration, $videoId);
        if ($yt) {
            cacheSet($ck, $yt, 600);
            return $yt;
        }
    }

    // 1) SoundCloud API v2 (ALLOW + MONETIZE integrais sem bloqueio de IP de datacenter)
    if ($title !== '') {
        $sc = resolveViaSoundCloud($title, $artist, $duration);
        if ($sc) {
            cacheSet($ck, $sc, 600);
            return $sc;
        }

        // 2) Saavn 320kbps AAC (catálogo oficial internacional e nacional sem bloqueio de IP)
        $saavn = resolveViaSaavn($title, $artist, $duration);
        if ($saavn) {
            cacheSet($ck, $saavn, 600);
            return $saavn;
        }
    }

    // 3) YouTube Official Audio / Topic (Invidious local=true -> Innertube -> yt-dlp + NodeJS)
    $yt = resolveViaYouTubeFull($title, $artist, $duration, $videoId);
    if ($yt) {
        cacheSet($ck, $yt, 600);
        return $yt;
    }

    // 4) Audius API
    if ($title !== '') {
        $audius = resolveViaAudius($title, $artist, $duration);
        if ($audius) {
            cacheSet($ck, $audius, 600);
            return $audius;
        }
    }

    cacheSet($negKey, ['neg' => 1], 15);
    return null;
}

function resolveAndMaterializeAudio(string $title, string $artist, int $duration = 0, string $videoId = '', bool $forceFresh = false): ?array {
    $idPart = $videoId !== '' ? ('vid:' . $videoId) : mb_strtolower($title . '|' . $artist);
    $cacheHash = md5($idPart);
    $ck = 'aud8:' . $cacheHash;
    $negKey = 'aud8neg:' . $cacheHash;

    if ($forceFresh) {
        purgeMaterializedAudio($cacheHash);
    } else {
        $existing = findExistingMaterializedAudio($cacheHash, $duration);
        if ($existing) return $existing;
        if (cacheGet($negKey)) return null;

        $cachedResolved = cacheGet($ck);
        if (is_array($cachedResolved) && !empty($cachedResolved['url'])) {
            $mat = materializeAudioCacheFile($cachedResolved, $cacheHash, $duration);
            if ($mat) return $mat;
        }
    }

    // Se pediu um videoId específico do YouTube (ex.: vídeo tocando em 2º plano), tenta ele primeiro
    if ($videoId !== '') {
        foreach (['resolveViaInvidious', 'resolveViaInnertube', 'resolveViaYtDlpSingle'] as $fn) {
            $cand = $fn($videoId);
            if (!$cand) continue;
            $mat = materializeAudioCacheFile($cand, $cacheHash, $duration);
            if ($mat) {
                cacheSet($ck, $cand, 600);
                return $mat;
            }
        }
    }

    // 1) SoundCloud completo (ALLOW + MONETIZE, sem prévia 30s e imune a bloqueio de IP YouTube)
    if ($title !== '') {
        $sc = resolveViaSoundCloud($title, $artist, $duration);
        if ($sc) {
            $mat = materializeAudioCacheFile($sc, $cacheHash, $duration);
            if ($mat) {
                cacheSet($ck, $sc, 600);
                return $mat;
            }
        }

        // 2) Saavn 320kbps AAC (catálogo oficial de gravadoras: Brenda Lee, a-ha, Dean Martin, Pop/Rock, etc.)
        $saavn = resolveViaSaavn($title, $artist, $duration);
        if ($saavn) {
            $mat = materializeAudioCacheFile($saavn, $cacheHash, $duration);
            if ($mat) {
                cacheSet($ck, $saavn, 600);
                return $mat;
            }
        }
    }

    // 3) Candidatos YouTube Official Audio / Topic (Invidious local=true -> Innertube -> yt-dlp + NodeJS)
    if ($videoId === '') {
        $ytCandidates = collectYouTubeCandidatesForTrack($title, $artist, $duration, '');
        foreach ($ytCandidates as $vid) {
            foreach (['resolveViaInvidious', 'resolveViaInnertube', 'resolveViaYtDlpSingle'] as $fn) {
                $cand = $fn($vid);
                if (!$cand) continue;
                $mat = materializeAudioCacheFile($cand, $cacheHash, $duration);
                if ($mat) {
                    cacheSet($ck, $cand, 600);
                    return $mat;
                }
            }
        }
    }

    // 4) Audius (descarta automaticamente nós 403)
    if ($title !== '') {
        $audius = resolveViaAudius($title, $artist, $duration);
        if ($audius) {
            $mat = materializeAudioCacheFile($audius, $cacheHash, $duration);
            if ($mat) {
                cacheSet($ck, $audius, 600);
                return $mat;
            }
        }
    }

    cacheSet($negKey, ['neg' => 1], 15);
    return null;
}

if ($action === 'home') {
    $ck = 'home_feed_v4';
    $cached = cacheGet($ck);
    if (is_array($cached) && !empty($cached['youtubeFeatured'])) jsonOk($cached);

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

    $youtubeFeatured = searchYouTube('shows ao vivo sertanejo musica brasil', 12);
    if (!$youtubeFeatured) {
        $youtubeFeatured = searchYouTube('videoclipes musicas mais tocadas brasil', 12);
    }

    $payload = [
        'trending' => $trending,
        'topArtists' => $topArtists,
        'genres' => $genres,
        'youtubeFeatured' => $youtubeFeatured,
    ];
    cacheSet($ck, $payload, $youtubeFeatured ? 1800 : 60);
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

if ($action === 'radio_icon') {
    $u = trim((string)($_GET['u'] ?? ''));
    $fallbackFile = dirname(__DIR__) . '/assets/icon-192.png';
    $serveFallback = static function () use ($fallbackFile): void {
        header('Content-Type: image/png');
        header('Cache-Control: public, max-age=3600');
        if (is_file($fallbackFile)) readfile($fallbackFile);
        exit;
    };
    if (!preg_match('~^https?://~i', $u)) $serveFallback();
    $host = (string)parse_url($u, PHP_URL_HOST);
    if ($host === '' || preg_match('/^(localhost|127\.|10\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.)/i', $host)) {
        $serveFallback();
    }
    $dir = '/tmp/zm_audio_cache';
    if (!is_dir($dir)) @mkdir($dir, 0775, true);
    $hash = md5($u);
    $imgFile = $dir . '/ico_' . $hash . '.bin';
    $mimeFile = $dir . '/ico_' . $hash . '.mime';
    $missFile = $dir . '/ico_' . $hash . '.miss';

    if (is_file($missFile) && filemtime($missFile) > time() - 3600) {
        $serveFallback();
    }
    if (is_file($imgFile) && is_file($mimeFile) && filemtime($imgFile) > time() - 86400) {
        header('Content-Type: ' . trim((string)@file_get_contents($mimeFile)));
        header('Cache-Control: public, max-age=86400');
        readfile($imgFile);
        exit;
    }

    $ch = curl_init($u);
    curl_setopt_array($ch, [
        CURLOPT_RETURNTRANSFER => true,
        CURLOPT_FOLLOWLOCATION => true,
        CURLOPT_MAXREDIRS => 5,
        CURLOPT_CONNECTTIMEOUT => 3,
        CURLOPT_TIMEOUT => 4,
        CURLOPT_SSL_VERIFYPEER => true,
        CURLOPT_HTTPHEADER => ['User-Agent: Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/128.0.0.0 Safari/537.36'],
    ]);
    $bytes = curl_exec($ch);
    $code = (int)curl_getinfo($ch, CURLINFO_RESPONSE_CODE);
    $ctype = strtolower(trim(explode(';', (string)curl_getinfo($ch, CURLINFO_CONTENT_TYPE))[0]));
    curl_close($ch);

    if ($code >= 200 && $code < 300 && is_string($bytes) && strlen($bytes) >= 64 && strlen($bytes) <= 524288 && strpos($ctype, 'image/') === 0) {
        @file_put_contents($imgFile, $bytes);
        @file_put_contents($mimeFile, $ctype);
        header('Content-Type: ' . $ctype);
        header('Cache-Control: public, max-age=86400');
        echo $bytes;
        exit;
    }
    @touch($missFile);
    $serveFallback();
}

if ($action === 'radios') {
    $tag = trim((string)($_GET['tag'] ?? ''));
    $q = trim((string)($_GET['q'] ?? ''));
    $stateFilter = trim((string)($_GET['state'] ?? ''));
    $ck = 'rad4:' . md5(mb_strtolower($tag . '|' . $q . '|' . $stateFilter));
    $cached = cacheGet($ck);
    if (is_array($cached) && count($cached) > 0) jsonOk(['radios' => $cached]);

    $params = [
        'countrycode' => 'BR',
        'hidebroken' => 'true',
        'order' => 'votes',
        'reverse' => 'true',
        'limit' => 45,
    ];
    if ($tag !== '') $params['tag'] = $tag;
    if ($q !== '') $params['name'] = $q;
    if ($stateFilter !== '') $params['state'] = $stateFilter;

    $hosts = [
        'https://de1.api.radio-browser.info',
        'https://fi1.api.radio-browser.info',
        'https://nl1.api.radio-browser.info',
        'https://at1.api.radio-browser.info',
    ];
    $rows = null;
    foreach ($hosts as $h) {
        $rows = httpGetJson($h . '/json/stations/search?' . http_build_query($params), 7);
        if (is_array($rows) && count($rows) > 0) break;
    }

    $radios = [];
    if (is_array($rows)) {
        foreach ($rows as $r) {
            $streamUrl = trim((string)($r['url_resolved'] ?? $r['url'] ?? ''));
            if ($streamUrl === '' || !preg_match('~^https?://~i', $streamUrl)) continue;
            if (!empty($r['hls']) || preg_match('~\.(?:m3u8|asx)(\?|$)~i', $streamUrl)) continue;
            $fav = trim((string)($r['favicon'] ?? ''));
            if ($fav !== '') {
                if (stripos($fav, 'http://') === 0) {
                    $fav = 'https://' . substr($fav, 7);
                }
                if (!preg_match('~^https://~i', $fav) || preg_match('~facebook\.com/photo|\.html?(\?|$)|\.php\?~i', $fav)) {
                    $fav = '';
                } else {
                    $fav = '/api/music.php?action=radio_icon&u=' . rawurlencode($fav);
                }
            }
            $radios[] = [
                'id' => (string)($r['stationuuid'] ?? md5($streamUrl)),
                'name' => trim((string)($r['name'] ?? 'Rádio FM')),
                'streamUrl' => $streamUrl,
                'favicon' => $fav,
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
    @set_time_limit(0);
    @ignore_user_abort(false);
    $url = trim((string)($_GET['url'] ?? ''));
    if (!preg_match('~^https?://~i', $url)) jsonErr(422, 'URL de rádio inválida.');
    $host = (string)parse_url($url, PHP_URL_HOST);
    if ($host === '' || preg_match('/^(localhost|127\.|10\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.)/i', $host)) {
        jsonErr(403, 'Host não permitido.');
    }

    // Desempacota links .m3u / .pls caso alguma estação retorne playlist em vez do stream direto
    if (preg_match('~\.(?:m3u|pls)(\?|$)~i', $url)) {
        [$pSt, $pBody] = httpGetRaw($url, 6);
        if ($pSt >= 200 && $pSt < 300 && $pBody !== '' && preg_match('~https?://[^\s"\'<>]+~i', $pBody, $pm)) {
            $innerHost = (string)parse_url($pm[0], PHP_URL_HOST);
            if ($innerHost !== '' && !preg_match('/^(localhost|127\.|10\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.)/i', $innerHost)) {
                $url = $pm[0];
            }
        }
    }

    header('X-Accel-Buffering: no');
    header('Cache-Control: no-store, no-cache, must-revalidate, no-transform');
    header('Pragma: no-cache');

    $headers = [
        'User-Agent: Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/128.0.0.0 Safari/537.36',
        'Icy-MetaData: 0',
    ];
    if (!empty($_SERVER['HTTP_RANGE'])) {
        $headers[] = 'Range: ' . $_SERVER['HTTP_RANGE'];
    }

    $streamProxyAttempt = static function (bool $verifySsl) use ($url, $headers): int {
        $sentBytes = 0;
        $ch = curl_init($url);
        curl_setopt_array($ch, [
            CURLOPT_FOLLOWLOCATION => true,
            CURLOPT_MAXREDIRS => 10,
            CURLOPT_CONNECTTIMEOUT => 6,
            CURLOPT_TIMEOUT => 0,
            CURLOPT_SSL_VERIFYPEER => $verifySsl,
            CURLOPT_SSL_VERIFYHOST => $verifySsl ? 2 : 0,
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
            CURLOPT_WRITEFUNCTION => static function ($ch, string $chunk) use (&$sentBytes): int {
                $sentBytes += strlen($chunk);
                echo $chunk;
                if (ob_get_level() > 0) @ob_flush();
                flush();
                return strlen($chunk);
            },
        ]);
        curl_exec($ch);
        $errNo = curl_errno($ch);
        curl_close($ch);
        return ($sentBytes === 0 && in_array($errNo, [35, 51, 58, 60], true)) ? $errNo : 0;
    };

    // Verifica SSL padrão primeiro; só permite fallback sem verificação em Icecast legados com certificado próprio
    if ($streamProxyAttempt(true) !== 0) {
        $streamProxyAttempt(false);
    }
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
    $ck = 'pod_ep2:' . md5($feedUrl);
    $cached = cacheGet($ck);
    if (is_array($cached) && count($cached) > 0) jsonOk(['episodes' => $cached]);

    [$st, $xmlStr] = httpGetRaw($feedUrl, 12);
    if ($st < 200 || $st >= 300 || $xmlStr === '') jsonErr(502, 'Não foi possível carregar os episódios.');

    $episodes = [];
    if (preg_match_all('~<(?:item|entry)\b[^>]*>(.*?)</(?:item|entry)>~is', $xmlStr, $matches)) {
        foreach (array_slice($matches[1], 0, 35) as $idx => $block) {
            $title = '';
            if (preg_match('~<title\b[^>]*>(?:<!\[CDATA\[)?(.*?)(?:\]\]>)?</title>~is', $block, $mt)) {
                $title = trim(strip_tags(html_entity_decode(trim($mt[1]), ENT_QUOTES | ENT_XML1, 'UTF-8')));
            }
            $audioUrl = '';
            if (preg_match('~<enclosure\b[^>]+url=["\']([^"\']+)["\']~is', $block, $me)) {
                $audioUrl = html_entity_decode(trim($me[1]), ENT_QUOTES | ENT_XML1, 'UTF-8');
            } elseif (preg_match('~<link\b[^>]+rel=["\']enclosure["\'][^>]+href=["\']([^"\']+)["\']~is', $block, $me2)) {
                $audioUrl = html_entity_decode(trim($me2[1]), ENT_QUOTES | ENT_XML1, 'UTF-8');
            } elseif (preg_match('~<media:content\b[^>]+url=["\']([^"\']+\.(?:mp3|m4a)[^"\']*)["\']~is', $block, $me3)) {
                $audioUrl = html_entity_decode(trim($me3[1]), ENT_QUOTES | ENT_XML1, 'UTF-8');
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

if ($action === 'warm') {
    @set_time_limit(45);
    $title = trim((string)($_GET['title'] ?? ''));
    $artist = trim((string)($_GET['artist'] ?? ''));
    $duration = (int)($_GET['duration'] ?? 0);
    if ($title === '') jsonOk(['warmed' => false]);
    $mat = resolveAndMaterializeAudio($title, $artist, $duration, '', false);
    jsonOk([
        'warmed' => (bool)$mat,
    ]);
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
    // Agora o endpoint stream entrega MP3/M4A contínuo nativo (mesmo para SoundCloud HLS), compatível com 2º plano/tela bloqueada
    $streamUrl = $resolved
        ? ('/api/music.php?action=stream&title=' . rawurlencode($title) . '&artist=' . rawurlencode($artist) . '&duration=' . $duration)
        : '';
    jsonOk([
        'videoId' => $videoId,
        'hasStream' => (bool)$resolved,
        'isHls' => false,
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
    @set_time_limit(0);
    $title = trim((string)($_GET['title'] ?? ''));
    $artist = trim((string)($_GET['artist'] ?? ''));
    $duration = (int)($_GET['duration'] ?? 0);
    $videoId = trim((string)($_GET['videoId'] ?? ''));
    $mode = (string)($_GET['mode'] ?? 'proxy');
    $download = !empty($_GET['download']);
    $forceFresh = !empty($_GET['fresh']);

    if ($mode === 'url') {
        $resolved = resolveAudioUrl($title, $artist, $duration, $videoId, $forceFresh);
        if (!$resolved) jsonErr(404, 'Áudio completo não encontrado para esta faixa.');
        jsonOk($resolved);
    }

    // Resolve entre múltiplas fontes (YouTube Oficial/Topic -> SoundCloud -> Audius), valida download completo,
    // remuxa M4A (+faststart) ou converte para MP3 192kbps e entrega via Nginx X-Accel-Redirect com HTTP 206 Range!
    $materialized = resolveAndMaterializeAudio($title, $artist, $duration, $videoId, $forceFresh);
    if ($materialized) {
        if ($download) {
            $safeName = preg_replace('/[^a-zA-Z0-9._ -]/', '', trim($artist . ' - ' . $title)) ?: 'musica';
            header('Content-Disposition: attachment; filename="' . $safeName . '.' . $materialized['ext'] . '"');
        }
        header('Content-Type: ' . $materialized['mime']);
        header('X-Accel-Redirect: ' . $materialized['internalUri']);
        exit;
    }

    $resolved = resolveAudioUrl($title, $artist, $duration, $videoId, true);
    if (!$resolved || !empty($resolved['isHls']) || !empty($resolved['needsTranscode'])) {
        jsonErr(404, 'Áudio completo não encontrado para esta faixa.');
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
