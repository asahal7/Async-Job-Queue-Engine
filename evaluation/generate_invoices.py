#!/usr/bin/env python3
"""Writes invoices.json: 50 invented invoices with known answers. Same seed, same output.

Every company, person and address is made up. The expected values come from the numbers used to build the
text, never from a model. Expected values are "as printed": invoices with wrong sums keep their wrong sums.
"""
import json
import random
from datetime import date, timedelta
from decimal import Decimal, ROUND_HALF_UP
from pathlib import Path

rng = random.Random(20251)
A = ["Larkmoor", "Pellwick", "Thornbury", "Quillhaven", "Brackenfold", "Ostermere", "Fennimarsh", "Dunwhistle",
     "Averstone", "Mirrowdale", "Kestrelby", "Hollinbrook"]
B = {"en": ["Joinery Ltd", "Office Supplies Ltd", "Web Studio LLC", "Plumbing & Heating Ltd", "Catering Co."],
     "de": ["Werkzeugbau GmbH", "Bürobedarf GmbH"], "fr": ["Menuiserie SARL", "Services SAS"]}
ITEMS = ["Oak shelf", "Site visit", "A4 paper box", "Logo design", "Copper pipe 22mm", "Desk lamp", "Hosting, 1 month",
         "Installation work", "Steel bracket", "Training session", "Printer toner", "Delivery"]
MONTHS = ["January", "February", "March", "April", "May", "June", "July", "August", "September", "October",
          "November", "December"]
SYMBOL = {"GBP": "£", "EUR": "€", "USD": "$", "JPY": "¥"}


def q(value, currency):
    return value.quantize(Decimal(1) if currency == "JPY" else Decimal("0.01"), ROUND_HALF_UP)


def fmt(value, style):
    s = f"{value:,}"                       # 1,234.50
    if style == "european":                # 1.234,50
        return s.replace(",", "#").replace(".", ",").replace("#", ".")
    return s if style == "comma" else s.replace(",", "")


def fmt_date(d, style):
    return {"iso": d.isoformat(), "long": f"{d.day} {MONTHS[d.month - 1]} {d.year}",
            "us": f"{MONTHS[d.month - 1][:3]} {d.day}, {d.year}", "slash": d.strftime("%d/%m/%Y"),
            "dots": d.strftime("%d.%m.%Y")}[style]


def build(i):
    layout = ["table", "receipt", "email", "german", "french"][i % 5]
    lang = {"german": "de", "french": "fr"}.get(layout, "en")
    currency = "EUR" if lang != "en" else ["GBP", "USD", "GBP", "EUR", "JPY"][(i // 5) % 5]
    number_style = "european" if lang != "en" else rng.choice(["comma", "plain"])
    supplier = f"{A[i % len(A)]} {rng.choice(B[lang])}"
    number = rng.choice([f"INV-{2000 + i}", f"{rng.randint(10, 99)}/{3000 + i}", f"R{rng.randint(100, 999)}-{i:03d}"])
    issued = date(2025, 1, 13) + timedelta(days=rng.randint(0, 200))
    issued = issued.replace(day=rng.randint(13, 28))          # day > 12, so 14/03/2025 is unambiguous
    date_style = {"german": "dots", "french": "slash"}.get(layout) or rng.choice(["iso", "long", "us", "slash"])

    lines = []
    for name in rng.sample(ITEMS, rng.randint(1, 6)):
        qty = Decimal(rng.randint(1, 12))
        price = q(Decimal(rng.randint(150, 90000)) / (1 if currency == "JPY" else 100), currency)
        lines.append([name, qty, price, qty * price])
    if i % 7 == 3:                                            # a discount is a negative line without qty or price
        lines.append(["Discount", None, None, -q(sum(l[3] for l in lines) / 10, currency)])
    subtotal = sum(l[3] for l in lines)
    rate = {"de": 19, "fr": 20}.get(lang) or rng.choice([20, 20, 5, 0, 10])
    tax = q(subtotal * rate / 100, currency)
    total = subtotal + tax

    # The last 10 invoices are defective on purpose and must end up in NEEDS_REVIEW.
    defect = None
    if i >= 40:
        defect = ["wrong total", "wrong subtotal", "no invoice number", "wrong tax", "no date"][i % 5]
        off = Decimal(rng.randint(1, 90)) if currency != "JPY" else Decimal(rng.randint(10, 900))
        if defect == "wrong total":
            total += off
        elif defect == "wrong subtotal":
            subtotal += off
            total = subtotal + tax
        elif defect == "wrong tax":
            tax += off
        elif defect == "no invoice number":
            number = None
        else:
            issued = None

    m = lambda v: fmt(v, number_style)
    s = SYMBOL[currency]
    d = fmt_date(issued, date_style) if issued else None
    due = fmt_date((issued or date(2025, 5, 20)) + timedelta(days=30), date_style) if issued else None
    customer = f"{A[(i + 5) % len(A)]} Primary School"
    order = f"PO-{rng.randint(10000, 99999)}"                 # a decoy next to the invoice number
    out = []
    if layout == "table":
        out += [supplier.upper() if i % 2 else supplier, "14 Example Street, Sampleton", "", "INVOICE"]
        out += [f"Invoice number: {number}"] if number else []
        out += [f"Your order: {order}"]
        out += [f"Invoice date: {d}", f"Payment due: {due}"] if d else []
        out += [f"Bill to: {customer}", "", f"{'Description':<24}{'Qty':>5}{'Unit price':>14}{'Amount':>14}"]
        out += [f"{n:<24}{'' if qt is None else str(qt):>5}{'' if p is None else m(p):>14}{m(a):>14}" for n, qt, p, a in lines]
        out += ["", f"Subtotal {currency} {m(subtotal)}", f"VAT ({rate}%) {currency} {m(tax)}", f"Total due {currency} {m(total)}"]
    elif layout == "receipt":
        out += [f"*** {supplier} ***"] + ([f"No. {number}"] if number else []) + ([f"Date {d}"] if d else [])
        out += [f"{n} {f'{qt} x {s}{m(p)} ' if qt is not None else ''}= {'-' if a < 0 else ''}{s}{m(abs(a))}" for n, qt, p, a in lines]
        out += [f"Net {s}{m(subtotal)}", f"Tax {rate}% {s}{m(tax)}", f"TOTAL {s}{m(total)} {currency}", "Thank you!"]
    elif layout == "email":
        out += [f"Hi {customer} team,", "", "Thanks for your business." + (f" This is invoice {number}" if number else " This is our invoice")
                + (f", issued on {d}" if d else "") + f" for your order {order}.", "", "What we did:"]
        out += [f"- {n}" + (f": {qt} at {s}{m(p)} each, " if qt is not None else ": ") + f"{'-' if a < 0 else ''}{s}{m(abs(a))}" for n, qt, p, a in lines]
        out += ["", f"That makes {s}{m(subtotal)} before tax. Tax at {rate}% is {s}{m(tax)}, so please pay {s}{m(total)} ({currency})"
                + (f" by {due}." if due else "."), "", "Best wishes,", "Accounts department", supplier]
    elif layout == "german":
        out += [supplier, "Beispielweg 3, 12345 Musterstadt", "", "RECHNUNG"] + ([f"Rechnungsnummer: {number}"] if number else [])
        out += [f"Rechnungsdatum: {d}", f"Zahlbar bis: {due}"] if d else []
        out += [f"Kunde: {customer}", "", "Beschreibung | Menge | Einzelpreis | Betrag"]
        out += [f"{n} | {'' if qt is None else qt} | {'' if p is None else m(p)} | {m(a)}" for n, qt, p, a in lines]
        out += ["", f"Nettobetrag: {m(subtotal)} €", f"MwSt. {rate} %: {m(tax)} €", f"Gesamtbetrag: {m(total)} €"]
    else:
        out += [supplier, "7 rue de l'Exemple", "", "FACTURE" + (f" n° {number}" if number else "")]
        out += [f"Date de facturation : {d}", f"Échéance : {due}"] if d else []
        out += [f"Client : {customer}", ""]
        out += [f"{n} ; {f'{qt} x {m(p)} € ; ' if qt is not None else ''}{m(a)} €" for n, qt, p, a in lines]
        out += ["", f"Total HT : {m(subtotal)} €", f"TVA {rate} % : {m(tax)} €", f"Total TTC : {m(total)} €"]

    text = lambda v: None if v is None else str(v)
    return {
        "id": f"{i + 1:02d}", "layout": layout, "defect": defect, "text": "\n".join(out),
        "expectedStatus": "NEEDS_REVIEW" if defect else "COMPLETED",
        "expected": {
            "supplier": supplier, "invoiceNumber": number, "date": issued.isoformat() if issued else None,
            "currency": currency, "subtotal": text(subtotal), "tax": text(tax), "total": text(total),
            "lineItems": [{"description": n, "quantity": text(qt), "unitPrice": text(p), "amount": text(a)} for n, qt, p, a in lines]}}


invoices = [build(i) for i in range(50)]
for inv in invoices:                                          # the answer key must be consistent with itself
    e = inv["expected"]
    sums_ok = (sum(Decimal(l["amount"]) for l in e["lineItems"]) == Decimal(e["subtotal"])
               and Decimal(e["subtotal"]) + Decimal(e["tax"]) == Decimal(e["total"]))
    complete = e["invoiceNumber"] is not None and e["date"] is not None
    assert (sums_ok and complete) == (inv["defect"] is None), inv["id"]
path = Path(__file__).with_name("invoices.json")
path.write_text(json.dumps(invoices, indent=1, ensure_ascii=False) + "\n", encoding="utf-8")
print(f"wrote {len(invoices)} invoices, {sum(1 for x in invoices if x['defect'])} defective")
