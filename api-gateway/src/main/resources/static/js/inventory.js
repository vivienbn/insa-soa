// Vue « Inventaire » : articles, approvisionnement, commandes en attente, réservations.
import { api } from './api.js';
import { $, esc, fmtMoney, fmtDate, badge, toast, showError, confirmDialog, isEditing, poller } from './ui.js';
import { store, refreshProducts, fillProductSelect } from './data.js';

let editingSku = null;
let auto;

export function initInventory() {
    $('#inv-refresh').addEventListener('click', () => loadAll().catch(showError));
    $('#product-form').addEventListener('submit', submitProduct);
    $('#product-cancel-edit').addEventListener('click', resetForm);
    $('#products-body').addEventListener('click', onProductAction);
    $('#products-body').addEventListener('keydown', (e) => {
        if (e.key === 'Enter' && e.target.matches('input[data-restock]')) {
            e.preventDefault();
            restock(e.target.dataset.restock, e.target.value);
        }
    });
    $('#backorders-process').addEventListener('click', processBackOrders);
    $('#reservations-filter').addEventListener('submit', (e) => {
        e.preventDefault();
        loadReservations().catch(showError);
    });
    $('#inv-check-form').addEventListener('submit', checkStock);
    auto = poller($('#inv-auto'), loadAll);
}

export async function showInventory() {
    await loadAll().catch(showError);
    auto.start();
}

export function hideInventory() {
    auto.stop();
}

async function loadAll() {
    await Promise.all([loadProducts(), loadBackOrders(), loadReservations()]);
}

// ---------------- Articles ----------------

async function loadProducts() {
    await refreshProducts();
    fillProductSelect($('#inv-check-sku'));
    const body = $('#products-body');
    if (isEditing(body)) return;
    body.innerHTML = store.products.map(p => `<tr>
        <td><strong>${esc(p.sku)}</strong></td>
        <td>${esc(p.name)}<div class="muted small">${esc(p.description || '')}</div></td>
        <td class="num">${fmtMoney(p.price)}</td>
        <td class="num ${p.quantity === 0 ? 'stock-zero' : ''}">${p.quantity}</td>
        <td class="actions">
            <span class="inline">
                <input type="number" min="1" value="5" data-restock="${esc(p.sku)}" aria-label="Quantité à ajouter">
                <button class="btn small" data-action="restock" data-sku="${esc(p.sku)}">+ Stock</button>
            </span>
            <button class="btn link" data-action="edit" data-sku="${esc(p.sku)}">Modifier</button>
            <button class="btn link danger-text" data-action="delete" data-sku="${esc(p.sku)}">Supprimer</button>
        </td>
    </tr>`).join('');
}

async function onProductAction(event) {
    const button = event.target.closest('button[data-action]');
    if (!button) return;
    const sku = button.dataset.sku;
    switch (button.dataset.action) {
        case 'restock': {
            const input = button.parentElement.querySelector('input');
            await restock(sku, input.value);
            break;
        }
        case 'edit':
            startEdit(store.products.find(p => p.sku === sku));
            break;
        case 'delete':
            if (!await confirmDialog(`Supprimer l'article ${sku} ?`,
                'Impossible s\'il est réservé ou attendu par une commande en cours.', 'Supprimer')) return;
            try {
                await api('DELETE', `/api/inventory/products/${encodeURIComponent(sku)}`);
                toast(`Article ${sku} supprimé.`, 'success');
                if (editingSku === sku) resetForm();
                await loadAll();
            } catch (e) {
                showError(e);
            }
            break;
    }
}

async function restock(sku, quantity) {
    try {
        const before = (await api('GET', '/api/inventory/backorders')).length;
        const product = await api('PATCH',
            `/api/inventory/products/${encodeURIComponent(sku)}/restock?quantity=${Number(quantity)}`);
        const after = (await api('GET', '/api/inventory/backorders')).length;
        const served = before - after;
        toast(`${sku} approvisionné : stock ${product.quantity}.`
            + (served > 0 ? ` ${served} ligne(s) en attente servie(s) → commandes confirmées.` : ''), 'success');
        document.activeElement.blur();
        await loadAll();
    } catch (e) {
        showError(e);
    }
}

function startEdit(product) {
    editingSku = product.sku;
    $('#product-form-title').textContent = `Modifier ${product.sku}`;
    $('#product-submit').textContent = 'Enregistrer';
    $('#product-cancel-edit').hidden = false;
    $('#p-sku').value = product.sku;
    $('#p-name').value = product.name;
    $('#p-description').value = product.description || '';
    $('#p-price').value = product.price;
    $('#p-quantity').value = product.quantity;
}

function resetForm() {
    editingSku = null;
    $('#product-form').reset();
    $('#product-form-title').textContent = 'Ajouter un article';
    $('#product-submit').textContent = 'Ajouter';
    $('#product-cancel-edit').hidden = true;
}

async function submitProduct(event) {
    event.preventDefault();
    const request = {
        sku: $('#p-sku').value.trim(),
        name: $('#p-name').value.trim(),
        description: $('#p-description').value.trim() || null,
        price: Number($('#p-price').value),
        quantity: Number($('#p-quantity').value),
    };
    try {
        if (editingSku) {
            await api('PUT', `/api/inventory/products/${encodeURIComponent(editingSku)}`, request);
            toast(`Article ${request.sku} mis à jour.`, 'success');
        } else {
            await api('POST', '/api/inventory/products', request);
            toast(`Article ${request.sku} ajouté.`, 'success');
        }
        resetForm();
        await loadAll();
    } catch (e) {
        showError(e);
    }
}

// ---------------- Commandes en attente d'approvisionnement ----------------

async function loadBackOrders() {
    const lines = await api('GET', '/api/inventory/backorders');
    $('#backorders-empty').hidden = lines.length > 0;
    $('#backorders-body').innerHTML = lines.map(b => `<tr>
        <td><strong>#${b.orderId}</strong> <span class="muted small">rév. ${b.orderRevision}</span></td>
        <td>${esc(b.sku)}</td>
        <td class="num">${b.quantity}</td>
        <td class="small muted">${fmtDate(b.createdAt)}</td>
    </tr>`).join('');
}

async function processBackOrders() {
    try {
        const served = await api('POST', '/api/inventory/backorders/process');
        toast(served.length
            ? `Commande(s) servie(s) : ${served.map(id => '#' + id).join(', ')}.`
            : 'Aucune commande en attente ne peut encore être servie.', served.length ? 'success' : 'info');
        await loadAll();
    } catch (e) {
        showError(e);
    }
}

// ---------------- Réservations ----------------

async function loadReservations() {
    const params = new URLSearchParams();
    if ($('#res-order').value) params.set('orderId', $('#res-order').value);
    if ($('#res-status').value) params.set('status', $('#res-status').value);
    const query = params.toString();
    const list = await api('GET', '/api/inventory/reservations' + (query ? `?${query}` : ''));
    list.sort((a, b) => b.id - a.id);
    const shown = list.slice(0, 50);
    $('#reservations-empty').hidden = shown.length > 0;
    $('#reservations-body').innerHTML = shown.map(r => `<tr>
        <td><strong>#${r.orderId}</strong></td>
        <td>${r.orderRevision}</td>
        <td>${esc(r.sku)}</td>
        <td class="num">${r.quantity}</td>
        <td>${badge(r.status, 'reservation')}</td>
        <td class="small muted">${fmtDate(r.updatedAt || r.createdAt)}</td>
    </tr>`).join('');
}

// ---------------- Vérification du stock ----------------

async function checkStock(event) {
    event.preventDefault();
    const sku = $('#inv-check-sku').value;
    const qty = Number($('#inv-check-qty').value);
    const result = $('#inv-check-result');
    try {
        const r = await api('GET', `/api/inventory/check?sku=${encodeURIComponent(sku)}&quantity=${qty}`);
        result.className = `result ${r.inStock ? 'ok' : 'ko'}`;
        result.textContent = r.inStock
            ? `✔ Disponible : ${r.availableQuantity} en stock pour ${r.requestedQuantity} demandé(s).`
            : `✖ Insuffisant : ${r.availableQuantity} en stock pour ${r.requestedQuantity} demandé(s).`;
    } catch (e) {
        result.className = 'result ko';
        result.textContent = e.message;
    }
}
