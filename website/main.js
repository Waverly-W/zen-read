const tabs = [...document.querySelectorAll('[role="tab"]')];
const preview = document.querySelector('#feature-image');
const previewLabel = document.querySelector('.preview-decoration');
const previews = {
  reader: { label: '舒适阅读', decoration: 'Aa' },
  comic: { label: '漫画阅读', decoration: 'Pow' },
  library: { label: '随身书库', decoration: 'Read' },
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
