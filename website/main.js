const tabs = [...document.querySelectorAll('[role="tab"]')];
const preview = document.querySelector('#feature-image');
const previewLabel = document.querySelector('.preview-decoration');
const previews = {
  reader: { label: '舒适阅读', decoration: 'Aa' },
  comic: { label: '漫画阅读', decoration: 'Pow' },
  feeds: { label: '订阅', decoration: 'RSS' },
  library: { label: '随身书库', decoration: 'Read' },
  notes: { label: '划线回顾', decoration: 'Note' },
  stats: { label: '阅读足迹', decoration: 'Day' },
  appearance: { label: '个性外观', decoration: 'You' },
};

function selectTab(tab) {
  for (const item of tabs) {
    const selected = item === tab;
    item.setAttribute('aria-selected', String(selected));
    item.tabIndex = selected ? 0 : -1;
    document.getElementById(item.getAttribute('aria-controls')).hidden = !selected;
  }

  const name = tab.dataset.tab;
  preview.src = `assets/${name}.webp`;
  preview.alt = `${previews[name].label}功能的应用实机截图`;
  previewLabel.textContent = previews[name].decoration;
}

for (const tab of tabs) {
  tab.addEventListener('click', () => selectTab(tab));
  tab.addEventListener('keydown', (event) => {
    const index = tabs.indexOf(tab);
    let next;
    if (event.key === 'ArrowRight') next = (index + 1) % tabs.length;
    else if (event.key === 'ArrowLeft') next = (index - 1 + tabs.length) % tabs.length;
    else if (event.key === 'Home') next = 0;
    else if (event.key === 'End') next = tabs.length - 1;
    else return;

    event.preventDefault();
    tabs[next].focus();
    selectTab(tabs[next]);
  });
}

// Version and size of the newest release, from the file the release workflow publishes next to the APK.
// The links work without it; this only adds "v0.8.1 · 18.7 MB" in front of the platform notes.
fetch('https://dl.magcraft.cn/latest/latest.json', { cache: 'no-cache' })
  .then((response) => (response.ok ? response.json() : null))
  .then((latest) => {
    if (!latest || !latest.version) return;
    const size = latest.size ? ` · ${(latest.size / 1048576).toFixed(1)} MB` : '';
    for (const element of document.querySelectorAll('[data-latest-version]')) {
      element.textContent = `v${latest.version}${size} · `;
    }
  })
  .catch(() => {});

// Nav links like #feeds open the matching tab and scroll to the feature panel.
function openTabFromHash() {
  const tab = document.getElementById(`tab-${location.hash.slice(1)}`);
  if (!tab || tab.getAttribute('role') !== 'tab') return;
  selectTab(tab);
  document.getElementById('experience').scrollIntoView();
}
window.addEventListener('hashchange', openTabFromHash);
openTabFromHash();
