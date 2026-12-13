// Vue « Clients » : enregistrement, modification, suppression.
import { api } from './api.js';
import { $, esc, toast, showError, confirmDialog } from './ui.js';
import { store, refreshCustomers } from './data.js';

let editingId = null;

export function initCustomers() {
    $('#cust-refresh').addEventListener('click', () => loadCustomers().catch(showError));
    $('#customer-form').addEventListener('submit', submitCustomer);
    $('#customer-cancel-edit').addEventListener('click', resetForm);
    $('#customers-body').addEventListener('click', onRowAction);
}

export async function showCustomers() {
    await loadCustomers().catch(showError);
}

async function loadCustomers() {
    await refreshCustomers();
    $('#customers-empty').hidden = store.customers.length > 0;
    $('#customers-body').innerHTML = store.customers.map(c => `<tr>
        <td><strong>${c.id}</strong></td>
        <td>${esc(c.firstName)} ${esc(c.lastName)}</td>
        <td>${esc(c.email)}</td>
        <td>${esc(c.phone || '—')}</td>
        <td>${esc([c.postalCode, c.city].filter(Boolean).join(' ') || '—')}</td>
        <td class="actions">
            <button class="btn link" data-action="edit" data-id="${c.id}">Modifier</button>
            <button class="btn link danger-text" data-action="delete" data-id="${c.id}">Supprimer</button>
        </td>
    </tr>`).join('');
}

async function onRowAction(event) {
    const button = event.target.closest('button[data-action]');
    if (!button) return;
    const id = Number(button.dataset.id);
    const customer = store.customers.find(c => c.id === id);
    if (button.dataset.action === 'edit') {
        startEdit(customer);
        return;
    }
    if (!await confirmDialog(`Supprimer ${customer.firstName} ${customer.lastName} ?`,
        'Ses commandes non expédiées seront automatiquement annulées et leur stock libéré.', 'Supprimer')) return;
    try {
        await api('DELETE', `/api/customers/${id}`);
        toast(`Client n°${id} supprimé : ses commandes en cours vont être annulées.`, 'success');
        if (editingId === id) resetForm();
        await loadCustomers();
    } catch (e) {
        showError(e);
    }
}

function startEdit(c) {
    editingId = c.id;
    $('#customer-form-title').textContent = `Modifier le client n°${c.id}`;
    $('#customer-cancel-edit').hidden = false;
    $('#c-first').value = c.firstName;
    $('#c-last').value = c.lastName;
    $('#c-email').value = c.email;
    $('#c-phone').value = c.phone || '';
    $('#c-address').value = c.address || '';
    $('#c-postal').value = c.postalCode || '';
    $('#c-city').value = c.city || '';
    $('#c-country').value = c.country || '';
}

function resetForm() {
    editingId = null;
    $('#customer-form').reset();
    $('#customer-form-title').textContent = 'Nouveau client';
    $('#customer-cancel-edit').hidden = true;
}

async function submitCustomer(event) {
    event.preventDefault();
    const value = (id) => $(id).value.trim() || null;
    const request = {
        firstName: value('#c-first'),
        lastName: value('#c-last'),
        email: value('#c-email'),
        phone: value('#c-phone'),
        address: value('#c-address'),
        postalCode: value('#c-postal'),
        city: value('#c-city'),
        country: value('#c-country'),
    };
    try {
        if (editingId) {
            await api('PUT', `/api/customers/${editingId}`, request);
            toast(`Client n°${editingId} mis à jour.`, 'success');
        } else {
            const created = await api('POST', '/api/customers', request);
            toast(`Client n°${created.id} enregistré.`, 'success');
        }
        resetForm();
        await loadCustomers();
    } catch (e) {
        showError(e);
    }
}
