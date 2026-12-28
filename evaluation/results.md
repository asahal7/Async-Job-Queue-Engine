# Evaluation results

Model `gemini-3.5-flash-lite`, 2026-12-28, one run, 50 of 50 invoices answered, 0 retried calls. All invoices are invented.

| Field | Correct | Checked | Accuracy |
|---|---|---|---|
| supplier | 50 | 50 | 100.0% |
| invoiceNumber | 50 | 50 | 100.0% |
| date | 50 | 50 | 100.0% |
| currency | 50 | 50 | 100.0% |
| subtotal | 50 | 50 | 100.0% |
| tax | 50 | 50 | 100.0% |
| total | 50 | 50 | 100.0% |
| number of line items | 50 | 50 | 100.0% |
| line description | 184 | 184 | 100.0% |
| line quantity | 184 | 184 | 100.0% |
| line unit price | 184 | 184 | 100.0% |
| line amount | 184 | 184 | 100.0% |
| **All fields** | 1136 | 1136 | 100.0% |

| Decision | Result |
|---|---|
| Good invoices accepted (COMPLETED) | 40 of 40 |
| Defective invoices caught (NEEDS_REVIEW) | 10 of 10 |
| Accepted although something was wrong | 0 |

## Mistakes

None.
