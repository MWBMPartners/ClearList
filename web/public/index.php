<?php
// Dreamhost currently prefers index.php, and the previous file returned HTTP 500.
// Serve the share pages and the built site instead.
header('Content-Type: text/html; charset=utf-8');
header('Cache-Control: no-store');

$uri = parse_url($_SERVER['REQUEST_URI'] ?? '/', PHP_URL_PATH);
$uri = is_string($uri) ? rtrim($uri, '/') : '';
if ($uri === '/join' && is_file(__DIR__ . '/join/index.html')) {
    readfile(__DIR__ . '/join/index.html');
    exit;
}
if ($uri === '/get' && is_file(__DIR__ . '/get/index.html')) {
    readfile(__DIR__ . '/get/index.html');
    exit;
}

$file = __DIR__ . '/index.html';
if (!is_file($file)) {
    http_response_code(500);
    header('Content-Type: text/plain; charset=utf-8');
    echo "ClearList is not deployed.\n";
    exit;
}
readfile($file);
