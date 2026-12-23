// The key is after the # so it never reaches the server. It works once and nothing can be worked out from it later,
// but don't leave it in the address bar or the history either: keep it in this tab only.
const fromLink = new URLSearchParams(location.hash.slice(1)).get('k');
if (fromLink) {
  sessionStorage.setItem('key', fromLink);
  history.replaceState(null, '', '/pair');
}
const key = sessionStorage.getItem('key');
document.getElementById('with-key').hidden = !key;
document.getElementById('no-key').hidden = Boolean(key);
if (key) {
  const link = new URLSearchParams({ hub: location.origin, k: key });
  const fallback = encodeURIComponent(`${location.origin}/`);
  // Naming the package hands the key to our app only, never to another app that claims the same kind of link.
  document.getElementById('open').href =
    `intent://pair?${link}#Intent;scheme=myfileshare;package=com.zidarc.myfileshare;S.browser_fallback_url=${fallback};end`;
}
