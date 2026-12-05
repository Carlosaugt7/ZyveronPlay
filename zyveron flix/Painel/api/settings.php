<?php
return [
    'mode'=>'desktop', 'local_panel'=>true, 'panel_base'=>'https://flix.loja-am.top',
    'reseller_code'=>'', 'private_dir'=>getenv('ZYVERON_PRIVATE_DIR') ?: '', 'https_origins'=>[], 'http_metadata_origins'=>[],
    'preferred_server_id'=>'', 'metadata_redirects'=>[], 'media_cdn_accounts'=>[],
    'relay_hosts'=>[], 'direct_cdn_hosts'=>[],
    'allow_http'=>getenv('ZYVERON_ALLOW_HTTP') !== '0',
];
