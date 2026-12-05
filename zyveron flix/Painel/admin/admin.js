document.querySelectorAll('.images section').forEach(function(section){
  var file=section.querySelector('[type=file]'),url=section.querySelector('[type=url]'),img=section.querySelector('img'),fallback=section.querySelector('.preview span'),blob='';
  function preview(){
    if(blob)URL.revokeObjectURL(blob);
    blob=file.files.length?URL.createObjectURL(file.files[0]):'';
    var src=blob||(/^https:\/\//i.test(url.value)?url.value:'');
    img.hidden=!src;fallback.hidden=!!src;
    if(src)img.src=src;else img.removeAttribute('src');
  }
  file.onchange=url.oninput=preview;
});

(function () {
  var list = document.getElementById('recent-diagnostics');
  if (!list) return;
  var pending = false;
  function editing() {
    return document.hidden || list.querySelector('details[open]');
  }
  list.addEventListener('click', function (event) {
    if (!event.target.hasAttribute('data-cancel-clear')) return;
    var details = list.querySelector('details');
    details.open = false;
    details.querySelector('summary').focus();
  });
  setInterval(function () {
    if (pending || editing()) return;
    pending = true;
    fetch('?page=diagnostics', {credentials:'same-origin',cache:'no-store'}).then(function (response) {
      if (response.ok) return response.text();
    }).then(function (html) {
      if (!html || editing()) return;
      var next = new DOMParser().parseFromString(html, 'text/html').getElementById('recent-diagnostics');
      if (next && next.innerHTML !== list.innerHTML) {
        var focused = document.activeElement;
        var restoreSummary = focused === list.querySelector('summary');
        var href = list.contains(focused) && focused.getAttribute('href');
        list.innerHTML = next.innerHTML;
        if (restoreSummary && list.querySelector('summary')) list.querySelector('summary').focus();
        if (href) {
          var links = list.querySelectorAll('a[href]');
          for (var i = 0; i < links.length; i++) {
            if (links[i].getAttribute('href') === href) { links[i].focus(); break; }
          }
        }
      }
    }).catch(function () {}).then(function () { pending = false; });
  }, 10000);
}());
