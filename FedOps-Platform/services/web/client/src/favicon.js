import fedopsIcon from './img/fedops_icon.png';

export function installFedOpsFavicon() {
  const link = document.querySelector('link[rel~="icon"]')
    || document.head.appendChild(document.createElement('link'));
  link.rel = 'icon';
  link.type = 'image/png';
  link.removeAttribute('sizes');
  link.href = fedopsIcon;
}
