<?php
declare(strict_types=1);

require_once __DIR__ . '/common.php';
sendCorsHeaders();

$rawInput = file_get_contents('php://input');
$jsonBody = is_string($rawInput) && $rawInput !== '' ? json_decode($rawInput, true) : null;

$mac = (string)($_REQUEST['mac'] ?? ($_SERVER['HTTP_X_ZYVERON_MAC'] ?? ($jsonBody['mac'] ?? '')));
$key = (string)($_REQUEST['deviceKey'] ?? $_REQUEST['key'] ?? ($_SERVER['HTTP_X_ZYVERON_KEY'] ?? ($jsonBody['deviceKey'] ?? ($jsonBody['key'] ?? ''))));
$force = !empty($_REQUEST['force']) || !empty($jsonBody['force']);

$device = verifyZyveronDevice($mac, $key, !$force);
jsonOk(['device' => $device]);
