'use strict';

const form = document.querySelector('#payment');
const fields = form.querySelector('fieldset');
const customer = document.querySelector('#customer');
const received = document.querySelector('#received');
const search = document.querySelector('#search');
const all = document.querySelector('#all');
const table = document.querySelector('#outstanding');
const error = document.querySelector('#error');
const overpayment = document.querySelector('#overpayment');
const voidForm = document.querySelector('#void-payment');
const currency = new Intl.NumberFormat('en-US', {style: 'currency', currency: 'USD'});
const originalAmount = receivedCents();
let current = customer.dataset.id ? {...customer.dataset} : null;
let fixedAmount = Boolean(form.dataset.id);
let amountEdited = false;
let rows, balance;

function cents(value) {
    const text = value.trim();
    if (!text) return 0;
    if (!/^(?:\d+(?:\.\d{0,2})?|\.\d{1,2})$/.test(text)) return null;
    const [whole, fraction = ''] = text.split('.');
    const amount = Number(whole + fraction.padEnd(2, '0'));
    return Number.isSafeInteger(amount) ? amount : null;
}

function receivedCents() {
    return cents(received.value.replace(/^\$/, '').replaceAll(',', ''));
}

function formatReceived() {
    const amount = receivedCents();
    if (received.value && amount !== null) received.value = currency.format(amount / 100);
}

function decimal(amount) {
    return (amount / 100).toFixed(2);
}

function warnBeforeLeaving(event) {
    event.preventDefault();
    event.returnValue = true;
}

function edited() {
    window.addEventListener('beforeunload', warnBeforeLeaving);
    error.textContent = '';
}

function allocated() {
    return rows.reduce((sum, row) => sum + row.amount, 0);
}

function apply(row, amount) {
    row.amount = amount;
    row.input.value = amount ? currency.format(amount / 100) : '';
    row.check.checked = amount > 0;
}

function summary() {
    const amount = receivedCents() ?? 0;
    const addBack = current && current.id === form.dataset.original ? originalAmount : 0;
    const remaining = balance + addBack - amount;
    overpayment.textContent = current && remaining < 0
        ? `Payment exceeds the outstanding balance by ${currency.format(-remaining / 100)}. Credits are not supported.` : '';
    document.querySelector('#apply').textContent = currency.format(amount / 100);
    document.querySelector('#remaining').textContent = currency.format(remaining / 100);
    const visible = rows.filter(row => !row.element.hidden);
    const count = visible.filter(row => row.check.checked).length;
    all.disabled = !visible.length;
    all.checked = count > 0 && count === visible.length;
    all.indeterminate = count > 0 && !all.checked;
}

function manualChange() {
    const total = allocated();
    received.value = total ? currency.format(total / 100) : '';
    summary();
}

function toggle(selection, checked) {
    for (const row of selection) {
        if (!checked) apply(row, 0);
        else if (!row.amount) apply(row, row.open);
    }
    manualChange();
}

// Adjust only the difference, leaving existing allocations in place where possible.
function distribute() {
    const amount = receivedCents();
    if (amount === null || rows.some(row => row.amount === null)) return;
    let delta = amount - allocated();
    for (const row of delta < 0 ? [...rows].reverse() : rows) {
        if (!delta) break;
        const change = delta > 0 ? Math.min(delta, Math.max(0, row.open - row.amount)) : Math.max(delta, -row.amount);
        if (change) apply(row, row.amount + change);
        delta -= change;
    }
    summary();
}

function commitAmount() {
    if (!amountEdited) return;
    const amount = receivedCents();
    if (amount === null) return;
    amountEdited = false;
    fixedAmount = Boolean(received.value.trim());
    distribute();
}

function setupRow(element) {
    const [check, input] = element.querySelectorAll('input');
    const row = {element, check, input, id: element.dataset.id, open: cents(element.dataset.open), amount: cents(input.value)};
    apply(row, row.amount);
    check.addEventListener('change', () => toggle([row], check.checked));
    input.addEventListener('focus', () => {
        if (row.amount) input.value = decimal(row.amount);
    });
    input.addEventListener('input', () => {
        row.amount = cents(input.value);
        check.checked = row.amount > 0;
    });
    input.addEventListener('change', manualChange);
    input.addEventListener('blur', () => {
        if (row.amount !== null) apply(row, row.amount);
    });
    return row;
}

function loadRows(body) {
    rows = Array.from(body.querySelectorAll('tr[data-id]'), setupRow);
    balance = cents(body.dataset.balance);
    document.querySelector('#customer-info').textContent = current?.paymentInfo ?? '';
    document.querySelector('#balance').textContent = currency.format(balance / 100);
    search.value = '';
    summary();
}

async function selectCustomer(item) {
    // The picker clears its selection while searching. Keep the last account until a choice is committed.
    if (!item || item.id === current?.id) return;
    const changing = current && (form.dataset.id || rows.some(row => row.input.value));
    if (changing && !confirm('Change customer? This clears the current invoice allocations.')) {
        restoreCustomer(current);
        return;
    }
    const params = new URLSearchParams({customer: item.id});
    if (form.dataset.id) params.set('payment', form.dataset.id);
    fields.disabled = true;
    try {
        const response = await fetch(`/payments/outstanding?${params}`);
        if (!response.ok) throw new Error();
        const container = document.createElement('table');
        container.innerHTML = await response.text();
        const body = container.querySelector('tbody[data-balance]');
        if (!body) throw new Error();
        current = {...item};
        table.tBodies[0].replaceWith(body);
        fields.disabled = false;
        loadRows(body);
        if (fixedAmount) distribute();
        else manualChange();
        edited();
    } catch {
        fields.disabled = false;
        restoreCustomer(current);
        error.textContent = 'Could not load outstanding invoices. Try selecting the customer again.';
    }
}

async function save(event) {
    event.preventDefault();
    if (fields.disabled || !validDates(form)) return;
    if (!fixedAmount) manualChange();
    commitAmount();
    error.textContent = '';
    const amount = receivedCents();
    if (!amount) {
        error.textContent = 'Enter a positive amount with up to two decimal places.';
        return;
    }
    if (overpayment.textContent) {
        received.focus();
        return;
    }
    const invalid = rows.find(row => row.amount === null || row.amount > row.open);
    if (invalid) {
        error.textContent = `Invoice ${invalid.id}: enter a valid payment up to the open balance.`;
        return;
    }
    if (allocated() !== amount) {
        error.textContent = 'Allocate exactly the amount received. Credits are not supported.';
        return;
    }
    const draft = {
        customerId: Number(current.id), amount: Number(decimal(amount)),
        method: document.querySelector('#method').value,
        paymentDate: isoDate(document.querySelector('#paymentDate')),
        reference: document.querySelector('#reference').value,
        memo: document.querySelector('#memo').value,
        allocations: rows.filter(row => row.amount).map(row => ({invoiceId: Number(row.id), amount: Number(decimal(row.amount))})),
        updatedAt: form.dataset.updatedAt,
        confirmed: false
    };
    fields.disabled = true;
    if (voidForm) voidForm.querySelector('button').disabled = true;
    try {
        while (true) {
            const response = await fetch(form.action, {
                method: 'POST', headers: {'Content-Type': 'application/json'}, body: JSON.stringify(draft)
            });
            const result = await response.json();
            if (result.warning && !draft.confirmed) {
                if (!confirm(result.warning)) break;
                draft.confirmed = true;
                continue;
            }
            if (response.ok && result.id) {
                window.removeEventListener('beforeunload', warnBeforeLeaving);
                location.replace('/payments');
                return;
            }
            error.textContent = result.error ?? result.warning ?? 'Check the payment fields and try again.';
            break;
        }
    } catch {
        error.textContent = 'Could not confirm the save. Check Payments before retrying.';
    }
    fields.disabled = false;
    if (voidForm) voidForm.querySelector('button').disabled = false;
}

loadRows(table.tBodies[0]);
const restoreCustomer = fields.disabled ? null : invoicePicker(customer, 'customers', selectCustomer, null);
form.addEventListener('submit', save);
document.querySelector('#clear-payment')?.addEventListener('click', () => {
    if (received.value || rows.some(row => row.input.value)) edited();
    amountEdited = false;
    fixedAmount = false;
    toggle(rows, false);
});
search.addEventListener('input', () => {
    const query = search.value.trim().toLowerCase();
    for (const row of rows) row.element.hidden = !row.element.textContent.toLowerCase().includes(query);
    summary();
});
search.addEventListener('keydown', event => {
    if (event.key === 'Enter') event.preventDefault();
});
all.addEventListener('change', () => {
    toggle(rows.filter(row => !row.element.hidden), all.checked);
});
form.addEventListener('beforeinput', event => {
    const input = event.target;
    if (event.data == null || !input.matches('[inputmode="decimal"]')) return;
    const next = input.value.slice(0, input.selectionStart) + event.data + input.value.slice(input.selectionEnd);
    if (!/^\d{0,10}(?:\.\d{0,2})?$/.test(next)) event.preventDefault();
});
received.addEventListener('input', () => {
    amountEdited = true;
    fixedAmount = true;
});
received.addEventListener('focus', () => {
    if (received.value.startsWith('$')) received.value = decimal(receivedCents());
});
received.addEventListener('blur', () => {
    commitAmount();
    formatReceived();
});
formatReceived();
form.addEventListener('input', event => {
    if (event.target !== search) edited();
});
voidForm?.addEventListener('submit', event => {
    if (!confirm(`Void this payment? This will restore ${currency.format(originalAmount / 100)} to the original customer's outstanding balance. This cannot be undone. Any unsaved changes will be lost.`)) event.preventDefault();
    else window.removeEventListener('beforeunload', warnBeforeLeaving);
});

if (!fields.disabled && !form.dataset.id) {
    const selected = rows.find(row => row.id === form.dataset.selected);
    if (selected) {
        apply(selected, selected.open);
        manualChange();
        edited();
    }
    if (!current) customer.focus();
}
