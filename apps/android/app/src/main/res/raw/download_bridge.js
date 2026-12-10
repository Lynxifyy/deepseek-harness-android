/*
 * WebView cannot hand a blob: URL to DownloadManager, so the DSH client's
 * "save file" anchors are intercepted here and their bytes are passed to the
 * native bridge instead. Installed once per top-level page load.
 */
(function () {
  if (window.__dshDownloadBridge) return;
  window.__dshDownloadBridge = true;

  function toBase64(blob) {
    return new Promise(function (resolve, reject) {
      var reader = new FileReader();
      reader.onload = function () {
        var result = String(reader.result || '');
        var comma = result.indexOf(',');
        resolve(comma >= 0 ? result.slice(comma + 1) : '');
      };
      reader.onerror = function () { reject(reader.error || new Error('read failed')); };
      reader.readAsDataURL(blob);
    });
  }

  function fileNameFor(anchor) {
    var name = anchor.getAttribute('download');
    return name && name.trim() ? name.trim() : 'download';
  }

  document.addEventListener('click', function (event) {
    var target = event.target;
    var anchor = target && target.closest ? target.closest('a[download]') : null;
    if (!anchor) return;
    var href = anchor.href || '';
    if (href.indexOf('blob:') !== 0 && href.indexOf('data:') !== 0) return;
    if (!window.DshAndroid) return;

    event.preventDefault();
    event.stopPropagation();
    fetch(href)
      .then(function (response) {
        if (!response.ok) throw new Error('HTTP ' + response.status);
        return response.blob();
      })
      .then(function (blob) {
        return toBase64(blob).then(function (encoded) {
          window.DshAndroid.saveBase64(fileNameFor(anchor),
            blob.type || 'application/octet-stream', encoded);
        });
      })
      .catch(function (error) {
        window.DshAndroid.reportError(String((error && error.message) || error));
      });
  }, true);
})();
