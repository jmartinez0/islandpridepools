'use strict';

const invoice = document.querySelector('#invoice');
const { kind, directory, conversion, origin: customerOrigin = '' } = invoice.dataset;
const estimate = kind === 'Estimate';
const locked = invoice.matches('.voided, .locked');
const customerInput = document.querySelector('#invoice-customer');
const info = document.querySelector('#customer-info');
const { invoiceDate, dueDate, notes } = invoice.elements;
const body = document.querySelector('#invoice-lines tbody');
const blankRow = document.querySelector('#blank-line').content.firstElementChild;
const money = new Intl.NumberFormat('en-US', { style: 'currency', currency: 'USD' });
const review = document.querySelector('#invoice-review');
const error = document.querySelector('#invoice-error');
let customer = customerInput.dataset.id ? { ...customerInput.dataset } : null;

function warnBeforeLeaving(event) {
    event.preventDefault();
    event.returnValue = true;
}

function markEdited() {
    window.addEventListener('beforeunload', warnBeforeLeaving);
}

if (invoice.dataset.duplicate || conversion) markEdited();
document.querySelector('#return-pending')?.addEventListener('submit', event => {
    const message = event.currentTarget.dataset.accepted === 'true'
        ? 'Revoke acceptance? This removes the customer’s acceptance and acceptance date immediately, even if you make no edits. The estimate will return to Pending and must be accepted again. Revoke acceptance and allow editing?'
        : 'Remove the rejection and return this estimate to Pending for editing?';
    if (!confirm(message)) event.preventDefault();
});
document.querySelector('#delete-estimate')?.addEventListener('submit', event => {
    if (!confirm('Permanently delete this estimate? This cannot be undone.')) event.preventDefault();
});
document.querySelector('#convert-estimate')?.addEventListener('click', event => {
    if (event.currentTarget.dataset.expired === 'true' && !confirm('This estimate has expired. Convert it to an invoice anyway?')) {
        event.preventDefault();
    }
});
invoice.addEventListener('input', markEdited);
document.querySelector('#void-invoice')?.addEventListener('submit', event => {
    const applied = Number(event.target.querySelector('button').dataset.applied);
    if (applied > 0) {
        event.preventDefault();
        alert(`This invoice has ${money.format(applied)} in applied payments. Remove or void those payments before voiding this invoice.`);
        return;
    }
    if (!confirm('Void this invoice? This cannot be undone. Any unsaved changes will be lost.')) {
        event.preventDefault();
        return;
    }
    window.removeEventListener('beforeunload', warnBeforeLeaving);
});

function inlineEditor(dialog, kind) {
    const form = dialog.querySelector('form');
    const fields = form.elements;
    const submit = form.querySelector('[type="submit"]');
    let select;
    form.addEventListener('submit', async event => {
        event.preventDefault();
        if (submit.disabled) return;
        if (kind === 'products' && fields.scope.value === 'invoice') {
            select({ id: 'custom', name: fields.name.value.trim(), description: fields.description.value,
                price: fields.price.value, taxable: String(fields.taxable.checked) });
            dialog.close();
            return;
        }
        const data = new URLSearchParams(new FormData(form));
        if (kind === 'products') data.set('taxable', fields.taxable.checked);
        const apply = select;
        submit.disabled = true;
        try {
            const save = async () => {
                const response = await fetch(form.action, { method: 'POST', body: data });
                if (!response.ok) throw new Error();
                return response.json();
            };
            let result = await save();
            if (result.warning) {
                if (!dialog.open || !confirm(result.warning)) return;
                data.set('confirmation', result.warning);
                result = await save();
            }
            if (result.error) return alert(result.error);
            if (!result.id) throw new Error();
            const response = await fetch(`/invoices/${kind}?id=${result.id}`);
            if (!response.ok) throw new Error();
            const fragment = document.createElement('template');
            fragment.innerHTML = await response.text();
            const option = fragment.content.querySelector('[data-id]');
            if (!option) return alert('Saved, but only active records can be selected.');
            document.querySelector(`#${kind}-options`).content.prepend(option);
            if (dialog.open && apply === select) {
                apply(option.dataset);
                dialog.close();
            }
        } catch {
            alert('Could not confirm the save. Check the directory before retrying.');
        } finally {
            submit.disabled = false;
        }
    });
    return (query, callback) => {
        select = callback;
        form.reset();
        if (kind === 'customers') {
            const [first, ...last] = query.split(/\s+/);
            fields.firstName.value = first;
            fields.lastName.value = last.join(' ');
            form.dispatchEvent(new Event('input'));
        } else {
            fields.name.value = query;
        }
        dialog.showModal();
    };
}

const addCustomer = inlineEditor(document.querySelector('#new-customer'), 'customers');
const addProduct = inlineEditor(document.querySelector('#product-dialog'), 'products');
if (!locked && !customerInput.readOnly) invoicePicker(customerInput, 'customers', item => {
    markEdited();
    customer = item;
    info.textContent = item?.info ?? '';
    calculate();
}, addCustomer);

function defaultDueDate(iso) {
    if (!iso) return '';
    const next = new Date(iso);
    const day = next.getUTCDate();
    next.setUTCMonth(next.getUTCMonth() + (estimate ? 13 : 2), 0);
    next.setUTCDate(Math.min(day, next.getUTCDate()));
    return displayDate(next.toISOString().slice(0, 10));
}

let autoExpire = dueDate.value === defaultDueDate(isoDate(invoiceDate));
dueDate.addEventListener('input', () => autoExpire = false);
invoiceDate.addEventListener('change', () => {
    const iso = isoDate(invoiceDate);
    if (!iso) return;
    if (!estimate || autoExpire) {
        dueDate.setCustomValidity('');
        dueDate.value = defaultDueDate(iso);
    }
    calculate();
});

function setupRow(row) {
    const product = row.querySelector('.product');
    invoicePicker(product, 'products', item => {
        markEdited();
        row.classList.toggle('awaiting-product', !item);
        for (const field of row.querySelectorAll('input:not(.product), textarea, .date-picker button')) {
            field.disabled = !item;
            field.setCustomValidity('');
        }
        if (!item) row.querySelector('.service-date').value = '';
        row.querySelector('.description').value = item?.description ?? '';
        row.querySelector('.quantity').value = item ? '1' : '';
        row.querySelector('.price').value = item?.price ?? '';
        row.querySelector('.tax').checked = item?.taxable === 'true';
        calculate();
    }, addProduct);
    row.querySelector('.delete-line').addEventListener('click', () => {
        markEdited();
        row.remove();
        if (!body.rows.length) addRow(false);
        calculate();
    });
}

function addRow(focus = true) {
    const row = blankRow.cloneNode(true);
    body.append(row);
    setupRow(row);
    calculate();
    if (focus) row.querySelector('.product').focus();
}

// Integer hundredths keep line rounding and sales tax consistent with PostgreSQL.
function scaled(input, positive = false) {
    const valid = /^(?:\d{1,10}(?:\.\d{0,2})?|\.\d{1,2})$/.test(input.value) && (!positive || Number(input.value) > 0);
    input.setCustomValidity(valid ? '' : positive ? 'Enter a positive quantity.' : 'Enter a nonnegative amount with up to two decimal places.');
    if (!valid) return 0n;
    const [whole, fraction = ''] = input.value.split('.');
    return BigInt(whole + fraction.padEnd(2, '0'));
}

function calculate(edited) {
    const suffolk = customer?.county === 'SUFFOLK' && isoDate(invoiceDate) >= invoice.dataset.rateChange;
    const rate = Number(invoice.dataset.quotedRate || (suffolk ? invoice.dataset.suffolkRate : invoice.dataset.baseRate));
    const county = { NASSAU: 'Nassau', SUFFOLK: 'Suffolk' }[customer?.county] ?? 'New York';
    const exempt = customer?.taxable === 'false';
    let subtotal = 0n;
    let taxable = 0n;
    for (const row of body.rows) {
        row.querySelector('th').textContent = row.sectionRowIndex + 1;
        const product = row.querySelector('.product');
        row.querySelector('.move').disabled = body.rows.length === 1;
        row.querySelector('.delete-line').hidden = body.rows.length === 1 && !product.value;
        const label = row.querySelector('.rate');
        const amount = row.querySelector('.amount');
        if (!product.dataset.id) {
            label.textContent = amount.value = '';
            continue;
        }
        const qty = scaled(row.querySelector('.quantity'), true);
        const price = row.querySelector('.price');
        if (edited === amount && qty) {
            const target = scaled(amount);
            const cents = (target * 100n + qty / 2n) / qty;
            price.value = (Number(cents) / 100).toFixed(2);
        }
        const line = (scaled(price) * qty + 50n) / 100n;
        if (edited !== amount && !amount.validity.customError) {
            amount.value = (Number(line) / 100).toFixed(2);
            amount.setCustomValidity('');
        } else if (edited === amount && amount.validity.valid && scaled(amount) !== line) {
            amount.setCustomValidity('This quantity cannot produce that amount with a two-decimal rate.');
        }
        subtotal += line;
        const tax = row.querySelector('.tax');
        tax.disabled = exempt;
        if (customer && !exempt && tax.checked) taxable += line;
        label.textContent = !customer ? 'Select customer' : exempt ? 'Exempt (0%)' : !tax.checked ? 'Nontaxable (0%)'
            : `${county} (${Number((rate * 100).toFixed(3))}%)`;
    }
    const salesTax = (taxable * BigInt(Math.round(rate * 100000)) + 50000n) / 100000n;
    const due = document.querySelector('#balance-due');
    if (due) {
        const paid = BigInt(Math.round(Number(due.dataset.applied) * 100));
        due.textContent = money.format(Number(subtotal + salesTax - paid) / 100);
    }
    for (const [id, cents] of [['subtotal', subtotal], ['sales-tax', salesTax], ['total', subtotal + salesTax]]) {
        document.getElementById(id).textContent = money.format(Number(cents) / 100);
    }
}

body.addEventListener('input', event => {
    if (event.target.matches('.quantity, .price')) {
        event.target.closest('tr').querySelector('.amount').setCustomValidity('');
    }
    if (event.target.matches('.tax')) calculate();
});
body.addEventListener('focusout', event => {
    if (event.target.matches('.quantity, .price, .amount')) calculate(event.target);
});
body.addEventListener('keydown', event => {
    if (event.key === 'Enter' && event.target.matches('.quantity, .price, .amount')) {
        event.preventDefault();
        event.target.blur();
    }
});
document.addEventListener('beforeinput', event => {
    if (event.data == null || !event.target.matches('[inputmode="decimal"]')) return;
    const field = event.target;
    const value = field.value.slice(0, field.selectionStart) + event.data + field.value.slice(field.selectionEnd);
    if (!/^\d{0,10}(?:\.\d{0,2})?$/.test(value)) event.preventDefault();
});

document.querySelector('#add-line').addEventListener('click', () => addRow());
let moving;
body.addEventListener('dragstart', event => {
    if (event.target.matches('.move')) moving = event.target.closest('tr');
});
body.addEventListener('dragend', () => moving = null);
body.addEventListener('dragover', event => {
    if (moving) event.preventDefault();
});
body.addEventListener('drop', event => {
    if (!moving) return;
    event.preventDefault();
    const target = event.target.closest('tr');
    if (target && target !== moving) {
        markEdited();
        if (moving.sectionRowIndex < target.sectionRowIndex) target.after(moving);
        else target.before(moving);
        calculate();
    }
});
body.addEventListener('keydown', event => {
    if (!event.target.matches('.move') || !['ArrowUp', 'ArrowDown'].includes(event.key)) return;
    event.preventDefault();
    const row = event.target.closest('tr');
    const up = event.key === 'ArrowUp';
    const target = up ? row.previousElementSibling : row.nextElementSibling;
    if (!target) return;
    markEdited();
    if (up) target.before(row);
    else target.after(row);
    event.target.focus();
    calculate();
});

const back = document.querySelector('.invoice-create > a');
const parentUrl = back.href;
const parentLabel = back.textContent;
if (location.hash === '#review') history.replaceState(null, '', location.pathname + location.search);
const createUrl = location.href;
const createTitle = document.title;
const heading = document.querySelector('h1');
const editorHeading = heading.textContent;
const number = document.querySelector('#invoice-number').textContent;
const email = review.elements;
let reviewedCustomer;
email.subject.value = email.subject.defaultValue.replace('{number}', number);

function preview(rows) {
    if (reviewedCustomer !== customer.id) {
        email.to.value = customer.email ?? '';
        email.cc.value = '';
        email.message.value = email.message.defaultValue.replace('{customer}', () => customer.name);
        reviewedCustomer = customer.id;
    }
    review.querySelector('#preview-number').textContent = number;
    review.querySelector('#preview-name').textContent = customer.name;
    review.querySelector('#preview-address').textContent = customer.address ?? '';
    review.querySelector('#preview-date').textContent = invoiceDate.value;
    review.querySelector('#preview-due').textContent = dueDate.value;
    for (const summary of review.querySelectorAll('.review-amounts')) {
        const table = summary.querySelector('tbody');
        table.replaceChildren();
        for (const row of rows) {
            const tr = table.insertRow();
            tr.insertCell().textContent = tr.sectionRowIndex + 1;
            for (const field of ['product', 'description', 'quantity', 'price', 'amount']) {
                tr.insertCell().textContent = row.querySelector('.' + field).value;
            }
        }
        const due = summary.querySelector('.balance-due');
        if (due) due.textContent = document.querySelector('#balance-due').textContent;
        for (const id of ['subtotal', 'sales-tax', 'total']) {
            summary.querySelector('.' + id).textContent = document.getElementById(id).textContent;
        }
    }
}

function selectedRows() {
    return [...body.rows].filter(row => row.querySelector('.product').dataset.id);
}

function displayPage() {
    const reviewing = location.hash === '#review';
    if (reviewing) {
        const rows = selectedRows();
        if (!rows.length || !validDates(invoice) || !invoice.reportValidity()) return history.back();
        preview(rows);
    }
    const actions = document.querySelector('#invoice-actions');
    if (actions) actions.hidden = reviewing;
    invoice.hidden = reviewing;
    review.hidden = !reviewing;
    back.href = reviewing ? createUrl : parentUrl;
    back.textContent = reviewing ? `← ${editorHeading}` : parentLabel;
    heading.textContent = reviewing ? `Review ${kind} ${number}` : editorHeading;
    document.title = createTitle.replace(editorHeading, heading.textContent);
    window.scrollTo(0, 0);
}

back.addEventListener('click', event => {
    if (review.hidden) return;
    event.preventDefault();
    history.back();
});
window.addEventListener('popstate', displayPage);
review.addEventListener('submit', event => {
    event.preventDefault();
    if (estimate) invoice.requestSubmit(document.querySelector('#simulate-send'));
});
document.querySelector('#review-save').addEventListener('click', () => invoice.requestSubmit());
invoice.addEventListener('submit', async event => {
    event.preventDefault();
    const save = invoice.querySelector('[type="submit"]');
    if (locked || save.disabled || !validDates(invoice)) return;
    const rows = selectedRows();
    if (!rows.length) {
        alert('Select a product or service.');
        body.querySelector('.product').focus();
        return;
    }
    if (event.submitter?.id === 'review-invoice') {
        history.pushState(null, '', '#review');
        return displayPage();
    }
    const lines = rows.map(row => {
        const product = row.querySelector('.product');
        return {
            productId: product.dataset.id === 'custom' ? null : Number(product.dataset.id),
            name: product.value, description: row.querySelector('.description').value,
            serviceDate: isoDate(row.querySelector('.service-date')),
            quantity: row.querySelector('.quantity').value, price: row.querySelector('.price').value,
            taxable: row.querySelector('.tax').checked
        };
    });
    const draft = { customerId: Number(customer.id), invoiceDate: isoDate(invoiceDate), dueDate: isoDate(dueDate), notes: notes.value, lines, updatedAt: invoice.dataset.updatedAt };
    if (conversion) {
        draft.estimateId = Number(conversion);
        draft.estimateUpdatedAt = invoice.dataset.estimateUpdatedAt;
    }
    (review.hidden ? invoice : review).querySelector('footer').prepend(error);
    save.disabled = true;
    error.textContent = '';
    try {
        const submit = () => fetch(invoice.action, {
            method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(draft)
        });
        let response = await submit();
        let result = await response.json();
        if (result.warning) {
            if (!confirm(result.warning)) {
                save.disabled = false;
                return;
            }
            draft.confirmed = true;
            response = await submit();
            result = await response.json();
        }
        if (!response.ok || !result.id) {
            error.textContent = result.error ?? `Check the ${kind.toLowerCase()} fields and try again.`;
            save.disabled = false;
            return;
        }
        window.removeEventListener('beforeunload', warnBeforeLeaving);
        if (estimate && event.submitter?.id === 'simulate-send') {
            const delivery = document.createElement('form');
            delivery.method = 'post';
            const url = new URL(`/estimates/${result.id}/send${customerOrigin}`, location.origin);
            url.searchParams.set('method', 'EMAIL');
            delivery.action = url.href;
            const recipient = document.createElement('input');
            recipient.type = 'hidden';
            recipient.name = 'email';
            recipient.value = email.to.value;
            delivery.append(recipient);
            document.body.append(delivery);
            delivery.submit();
            return;
        }
        location.replace(directory);
    } catch {
        error.textContent = `Could not confirm the save. Check ${kind}s before retrying.`;
        save.disabled = false;
    }
});

if (!locked) for (const row of body.rows) setupRow(row);
calculate();
if (locked) {
    for (const field of invoice.elements) field.disabled = true;
} else if (!customer) customerInput.focus();
