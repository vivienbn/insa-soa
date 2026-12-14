// Point d'entrée : navigation entre les vues.
import { initOrders, showOrders, hideOrders } from './orders.js';
import { initInventory, showInventory, hideInventory } from './inventory.js';
import { initCustomers, showCustomers } from './customers.js';

const VIEWS = {
    orders: { show: showOrders, hide: hideOrders },
    inventory: { show: showInventory, hide: hideInventory },
    customers: { show: showCustomers, hide: () => {} },
};
let current = null;

function route() {
    const name = VIEWS[location.hash.slice(1)] ? location.hash.slice(1) : 'orders';
    if (current && current !== name) VIEWS[current].hide();
    current = name;
    document.querySelectorAll('.view').forEach(v => v.classList.toggle('active', v.id === `view-${name}`));
    document.querySelectorAll('.tab').forEach(t => t.classList.toggle('active', t.dataset.view === name));
    VIEWS[name].show();
}

initOrders();
initInventory();
initCustomers();
window.addEventListener('hashchange', route);
route();
