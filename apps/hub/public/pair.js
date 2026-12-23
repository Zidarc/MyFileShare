// The key is after the # so it never reaches the server. Hand it to our app only (the package name), never to another app
// that might claim the same kind of link.
const key = new URLSearchParams(location.hash.slice(1)).get('k');
document.getElementById('with-key').hidden = !key;
document.getElementById('no-key').hidden = Boolean(key);
if (key) {
  const link = new URLSearchParams({ hub: location.origin, k: key });
  const fallback = encodeURIComponent(`${location.origin}/`);
  document.getElementById('open').href =
    `intent://pair?${link}#Intent;scheme=myfileshare;package=com.zidarc.myfileshare;S.browser_fallback_url=${fallback};end`;
}
