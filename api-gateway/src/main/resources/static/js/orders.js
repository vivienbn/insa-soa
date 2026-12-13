// Vue « Commandes » : création, modification, annulation, expédition, suppression et suivi de la saga.
import { api } from './api.js';
import { $, esc, fmtMoney, fmtDate, badge, toast, showError, confirmDialog, isEditing, poller } from './ui.js';
import { store, refreshProducts, refreshCustomers, customerName, fillProductSelect, fillCustomerSelect } from './data.js';

const MODIFIABLE = ['CREATED', 'PENDING_STOCK', 'CONFIRMED'];
const lastStatus = new Map();   // id -> "statut/révision", pour signaler les changements
let orders = [];
let editingId = null;
let auto;

export function initOrders() {
    $('#order-refresh').addEventListener('click', () => loadAll().catch(showError));
    $('#order-filter-status').addEventListener('change', () => loadOrders().catch(showError));
    $('#order-filter-customer').addEventListener('change', () => loadOrders().catch(showError));
    $('#order-add-line').addEventListener('click', () => addLine());
    $('#order-cancel-edit').addEventListener('click', resetForm);
    $('#order-form').addEventListener('submit', submitOrder);
    $('#order-stock-form').addEventListener('submit', checkStock);
    $('#orders-body').addEventListener('click', onRowAction);
    auto = poller($('#order-auto'), loadOrders);
}

export async function showOrders() {
    await loadAll().catch(showError);
    if (!$('#order-lines').children.length) addLine();
    auto.start();
}

export function hideOrders() {
    auto.stop();
}

async function loadAll() {
    await Promise.all([
        refreshProducts(),
        refreshCustomers().catch(() => { store.customers = []; }), // liste réservée aux admins en mode sécurisé
    ]);
    fillCustomerSelect($('#order-filter-customer'), { emptyLabel: 'Tous les clients' });
    $('#customers-list').innerHTML = store.customers
        .map(c => `<option value="${c.id}">${esc(c.firstName)} ${esc(c.lastName)}</option>`).join('');
    document.querySelectorAll('#order-lines select').forEach(s => fillProductSelect(s));
    fillProductSelect($('#order-stock-sku'));
    await loadOrders();
}

async function loadOrders() {
    const params = new URLSearchParams();
    if ($('#order-filter-status').value) params.set('status', $('#order-filter-status').value);
    if ($('#order-filter-customer').value) params.set('customerId', $('#order-filter-customer').value);
    const query = params.toString();
    orders = await api('GET', '/api/orders' + (query ? `?${query}` : ''));
    orders.sort((a, b) => b.id - a.id);
    render();
}

function render() {
    const body = $('#orders-body');
    if (isEditing(body)) return;
    $('#orders-empty').hidden = orders.length > 0;
    body.innerHTML = orders.map(o => {
        const key = `${o.status}/${o.revision}`;
        const changed = lastStatus.has(o.id) && lastStatus.get(o.id) !== key;
        lastStatus.set(o.id, key);
        const modifiable = MODIFIABLE.includes(o.status);
        return `<tr class="${changed ? 'flash' : ''}">
            <td><strong>#${o.id}</strong><div class="muted small">rév. ${o.revision}</div></td>
            <td>${esc(customerName(o.customerId))}<div class="muted small">client n°${o.customerId}</div></td>
            <td>${badge(o.status)}${o.statusReason ? `<div class="reason">${esc(o.statusReason)}</div>` : ''}</td>
            <td>${o.items.map(i => `<span class="chip">${esc(i.sku)} × ${i.quantity}</span>`).join('')}</td>
            <td class="num">${o.status === 'CREATED' ? '<span class="muted">calcul…</span>' : fmtMoney(o.totalAmount)}</td>
            <td class="small muted">${fmtDate(o.updatedAt)}</td>
            <td class="actions">
                ${modifiable ? `<button class="btn link" data-action="edit" data-id="${o.id}">Modifier</button>` : ''}
                ${o.status === 'CONFIRMED' ? `<button class="btn link" data-action="ship" data-id="${o.id}">Expédier</button>` : ''}
                ${modifiable ? `<button class="btn link" data-action="cancel" data-id="${o.id}">Annuler</button>` : ''}
                <button class="btn link danger-text" data-action="delete" data-id="${o.id}">Supprimer</button>
            </td>
        </tr>`;
    }).join('');
}

async function onRowAction(event) {
    const button = event.target.closest('button[data-action]');
    if (!button) return;
    const id = Number(button.dataset.id);
    const order = orders.find(o => o.id === id);
    try {
        switch (button.dataset.action) {
            case 'edit':
                startEdit(order);
                return;
            case 'ship':
                await api('PUT', `/api/orders/${id}/ship`);
                toast(`Commande #${id} expédiée.`, 'success');
                break;
            case 'cancel':
                if (!await confirmDialog(`Annuler la commande #${id} ?`,
                    'Le stock réservé sera rendu à l\'inventaire.', 'Annuler la commande')) return;
                await api('PUT', `/api/orders/${id}/cancel`);
                toast(`Commande #${id} annulée : le stock va être libéré.`, 'success');
                break;
            case 'delete':
                if (!await confirmDialog(`Supprimer la commande #${id} ?`,
                    'La commande sera effacée ; si elle était active, son stock sera libéré.', 'Supprimer')) return;
                await api('DELETE', `/api/orders/${id}`);
                toast(`Commande #${id} supprimée.`, 'success');
                if (editingId === id) resetForm();
                break;
        }
        await loadOrders();
    } catch (e) {
        showError(e);
    }
}

// ---------------- Formulaire de commande ----------------

function addLine(sku, quantity = 1) {
    const line = document.createElement('div');
    line.className = 'line';
    line.innerHTML = `<select aria-label="Article"></select>
        <input type="number" min="1" value="${quantity}" aria-label="Quantité" required>
        <button type="button" class="btn icon" title="Retirer">✕</button>`;
    const select = line.querySelector('select');
    fillProductSelect(select);
    if (sku) {
        if (![...select.options].some(o => o.value === sku)) {
            select.insertAdjacentHTML('beforeend', `<option value="${esc(sku)}">${esc(sku)} (inconnu)</option>`);
        }
        select.value = sku;
    }
    line.querySelector('button').addEventListener('click', () => {
        if ($('#order-lines').children.length > 1) line.remove();
    });
    $('#order-lines').appendChild(line);
}

function startEdit(order) {
    editingId = order.id;
    $('#order-form-title').textContent = `Modifier la commande #${order.id}`;
    $('#order-submit').textContent = 'Enregistrer (nouvelle révision)';
    $('#order-cancel-edit').hidden = false;
    $('#order-customer').value = order.customerId;
    $('#order-lines').innerHTML = '';
    order.items.forEach(i => addLine(i.sku, i.quantity));
    $('#order-form').scrollIntoView({ behavior: 'smooth', block: 'nearest' });
}

function resetForm() {
    editingId = null;
    $('#order-form-title').textContent = 'Nouvelle commande';
    $('#order-submit').textContent = 'Passer la commande';
    $('#order-cancel-edit').hidden = true;
    $('#order-lines').innerHTML = '';
    addLine();
}

async function submitOrder(event) {
    event.preventDefault();
    const items = [...document.querySelectorAll('#order-lines .line')].map(line => ({
        sku: line.querySelector('select').value,
        quantity: Number(line.querySelector('input').value),
    }));
    const request = { customerId: Number($('#order-customer').value), items };
    try {
        if (editingId) {
            const order = await api('PUT', `/api/orders/${editingId}`, request);
            toast(`Commande #${order.id} modifiée (révision ${order.revision}) : nouvelle réservation en cours…`, 'success');
            resetForm();
        } else {
            const order = await api('POST', '/api/orders', request);
            toast(`Commande #${order.id} enregistrée : réservation du stock en cours…`, 'success');
        }
        await loadOrders();
        setTimeout(() => refreshProducts().then(() => {
            document.querySelectorAll('#order-lines select').forEach(s => fillProductSelect(s));
            fillProductSelect($('#order-stock-sku'));
        }).catch(() => {}), 2000);
    } catch (e) {
        showError(e);
    }
}

async function checkStock(event) {
    event.preventDefault();
    const sku = $('#order-stock-sku').value;
    const qty = Number($('#order-stock-qty').value);
    const result = $('#order-stock-result');
    try {
        const r = await api('GET', `/api/orders/stock-check?sku=${encodeURIComponent(sku)}&quantity=${qty}`);
        result.className = `result ${r.inStock ? 'ok' : 'ko'}`;
        result.textContent = r.inStock
            ? `✔ Disponible : ${r.availableQuantity} en stock pour ${r.requestedQuantity} demandé(s).`
            : `✖ Insuffisant : ${r.availableQuantity} en stock pour ${r.requestedQuantity} demandé(s).`;
    } catch (e) {
        result.className = 'result ko';
        result.textContent = e.message;
    }
}
