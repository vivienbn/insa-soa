// Petits utilitaires d'interface : échappement, formats, badges, notifications, confirmation.

export const $ = (selector) => document.querySelector(selector);

export function esc(value) {
    return String(value ?? '').replace(/[&<>"']/g, c => ({
        '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;',
    }[c]));
}

const money = new Intl.NumberFormat('fr-FR', { style: 'currency', currency: 'EUR' });
export const fmtMoney = (v) => (v === null || v === undefined ? '—' : money.format(v));

export function fmtDate(iso) {
    if (!iso) return '—';
    const d = new Date(iso);
    return d.toLocaleString('fr-FR', { day: '2-digit', month: '2-digit', hour: '2-digit', minute: '2-digit', second: '2-digit' });
}

const LABELS = {
    // commandes
    CREATED: 'En validation',
    PENDING_STOCK: 'En attente de stock',
    CONFIRMED: 'Confirmée',
    SHIPPED: 'Expédiée',
    CANCELLED: 'Annulée',
    REJECTED: 'Refusée',
    // réservations de stock
    PENDING: 'En attente',
    RESERVED: 'Réservé',
    RELEASED: 'Libéré',
};
const RESERVATION_LABELS = { SHIPPED: 'Expédié', CANCELLED: 'Annulé' };

export function badge(status, kind = 'order') {
    const label = (kind === 'reservation' && RESERVATION_LABELS[status]) || LABELS[status] || status;
    return `<span class="badge ${esc(status)}">${esc(label)}</span>`;
}

export function toast(message, type = 'info', title) {
    const el = document.createElement('div');
    el.className = `toast ${type}`;
    el.innerHTML = (title ? `<strong>${esc(title)}</strong>` : '') + esc(message);
    $('#toasts').appendChild(el);
    setTimeout(() => el.remove(), type === 'error' ? 7000 : 4500);
}

export function showError(error) {
    toast(error.message || String(error), 'error', error.status ? `Erreur ${error.status}` : 'Erreur');
}

/** Boîte de confirmation intégrée à la page (pas de window.confirm). */
export function confirmDialog(title, text, confirmLabel = 'Confirmer') {
    const modal = $('#modal');
    $('#modal-title').textContent = title;
    $('#modal-text').textContent = text;
    $('#modal-yes').textContent = confirmLabel;
    modal.hidden = false;
    $('#modal-yes').focus();
    return new Promise(resolve => {
        const close = (answer) => {
            modal.hidden = true;
            $('#modal-yes').onclick = $('#modal-no').onclick = modal.onclick = null;
            document.removeEventListener('keydown', onKey);
            resolve(answer);
        };
        const onKey = (e) => { if (e.key === 'Escape') close(false); };
        $('#modal-yes').onclick = () => close(true);
        $('#modal-no').onclick = () => close(false);
        modal.onclick = (e) => { if (e.target === modal) close(false); };
        document.addEventListener('keydown', onKey);
    });
}

/** Ne pas redessiner un tableau pendant que l'utilisateur saisit dedans (actualisation auto). */
export const isEditing = (container) => container.contains(document.activeElement)
    && ['INPUT', 'SELECT'].includes(document.activeElement.tagName);

/** Actualisation périodique d'une vue, active seulement quand la case est cochée. */
export function poller(checkbox, task, intervalMs = 2500) {
    let timer = null;
    const stop = () => { clearInterval(timer); timer = null; };
    const start = () => {
        stop();
        if (checkbox.checked) timer = setInterval(() => task().catch(() => {}), intervalMs);
    };
    checkbox.addEventListener('change', start);
    return { start, stop };
}
