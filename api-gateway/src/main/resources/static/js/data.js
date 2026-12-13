// Données de référence partagées entre les vues (articles et clients).
import { api } from './api.js';
import { esc } from './ui.js';

export const store = { products: [], customers: [] };

export async function refreshProducts() {
    store.products = await api('GET', '/api/inventory/products');
    store.products.sort((a, b) => a.sku.localeCompare(b.sku));
    return store.products;
}

export async function refreshCustomers() {
    store.customers = await api('GET', '/api/customers');
    store.customers.sort((a, b) => a.id - b.id);
    return store.customers;
}

export function customerName(id) {
    const c = store.customers.find(x => x.id === id);
    return c ? `${c.firstName} ${c.lastName}` : `Client n°${id} (supprimé)`;
}

/** Remplit une liste déroulante d'articles en conservant la sélection courante. */
export function fillProductSelect(select, { withStock = true } = {}) {
    const current = select.value;
    select.innerHTML = store.products.map(p =>
        `<option value="${esc(p.sku)}">${esc(p.sku)} — ${esc(p.name)}${withStock ? ` (stock ${p.quantity})` : ''}</option>`
    ).join('');
    if (current && store.products.some(p => p.sku === current)) select.value = current;
}

export function fillCustomerSelect(select, { emptyLabel } = {}) {
    const current = select.value;
    select.innerHTML = (emptyLabel !== undefined ? `<option value="">${esc(emptyLabel)}</option>` : '')
        + store.customers.map(c =>
            `<option value="${c.id}">n°${c.id} — ${esc(c.firstName)} ${esc(c.lastName)}</option>`).join('');
    if (current && [...select.options].some(o => o.value === current)) select.value = current;
}
