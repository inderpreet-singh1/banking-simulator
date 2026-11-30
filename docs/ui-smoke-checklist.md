# Browser and JavaFX Smoke Checklist — 2.0.5

Use a disposable database file for this walkthrough. It writes transactions and fraud-alert reviews.

The captured JavaFX sign-in screen is [available here](screenshots/javafx-login.png). It was captured from the running application with an isolated in-memory database and contains no customer data. The authenticated dashboard and customer workflows are covered by the checklist below; use the disposable database before taking further screenshots.

## Prepare test data

In PowerShell, start with an isolated H2 file and a low fraud threshold:

```powershell
$env:BANK_DB_URL = 'jdbc:h2:file:./data/ui-smoke;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000'
$env:BANK_FRAUD_LARGE_AMOUNT = '10.00'
```

Run the web interface with `java -jar target/banking-simulator-2.0.5-all.jar --web`, then open `http://127.0.0.1:8080`. Register a customer and create a Current account. Sign in as the demo administrator (`admin` / `Admin!2026!x`) to check the admin views. If the database already has an administrator password, use that configured password instead.

## Browser checks

| Action | Expected result |
| --- | --- |
| Open customer registration and submit a new username with a 12+ character password | Success message appears, and the customer can sign in. |
| Submit the same username again | Clear duplicate-name message appears and no second user is created. |
| Use the dashboard sidebar links | Each link scrolls to or opens its section; admin-only links appear only for administrators. |
| Open an account from the account list | Detail page shows authorized account information, minimum/current balance, open date, recent activity, full statement, and PDF action. A second customer cannot open that account page. |
| Open Profile & security | Display name, username, role, and visible account summary match the signed-in customer; edit and save the display name, confirm it persists after reload, and verify password change still revokes other web sessions. |
| Review the dashboard colors at desktop and mobile widths | Navy sidebar, royal-blue primary actions, green deposits, red withdrawals, amber new fraud reviews, white cards, and readable charcoal text appear consistently. |
| Open the customer dashboard and change analytics range | Chart and account totals load from the selected database. |
| Load analytics and the admin monitor on a throttled connection | Shimmer placeholders are replaced by real values or a clear error; no placeholder numbers appear as transaction data. Reduced-motion preference disables shimmer. |
| Open statements with enough transactions for more than one page | Next/Previous preserve account, date, and status filters; page counts match the returned rows. |
| Submit a deposit of `12.00` | Balance updates once and a `LARGE_AMOUNT` alert appears in the admin monitor. |
| Attempt an amount above the configured transaction cap, then exceed the remaining daily allowance | The request is rejected with a clear limit message; the balance remains unchanged. |
| Repeat the same submitted form request with the same key | The transaction is replayed; the balance and transaction count do not increase again. |
| Submit a deposit or withdrawal and cancel the confirmation dialog | No POST is submitted and the account balance stays unchanged. |
| Initiate a transfer and cancel the confirmation dialog | No POST is submitted and both account balances stay unchanged. |
| As admin, reverse a successful deposit or transfer and confirm the modal | One reversal row appears, balances move by the opposite amount, reconciliation remains balanced, and a duplicate reversal is rejected. |
| Open the statement screen and download a statement | PDF shows the account, opening/closing balances, and per-row running balances. |
| Download the deposit receipt | PDF contains that transaction ID, amount, and successful status. |
| Sign in as admin and change the alert to `ESCALATED` with a note | The alert shows its new status, reviewer, and timestamp after refresh. |
| Open an admin daily/monthly report | Counts and failed transactions match the selected period; CSV and Excel exports preserve selected dates and fraud alert filters. |
| Run a short workload while watching the admin monitor | Execution/database latency and TPS charts update from measured requests; peak concurrency and lock metrics change when operations contend. |
| Sign in as a customer and request the admin monitor or submit an alert review | Access is denied. |

## JavaFX checks

Keep the same `BANK_DB_URL` and fraud threshold, then run `.\mvnw.cmd javafx:run` in a second terminal. Sign in with the same customer/admin accounts and verify:

1. Register a new customer from the JavaFX login screen; confirm the success message, then try the same username again and confirm the duplicate warning.
2. Confirm the dark navy tab navigation, royal-blue selected tab and primary actions, white content panels, and light-blue workspace background.
3. Analytics tab displays amount and outcome charts plus account statistics; deposits are green and withdrawals are red.
4. Deposit, withdrawal, and transfer show a confirmation dialog with the amount and account numbers; cancelling has no effect. Confirming applies one movement, and repeated clicks are disabled while it is processing.
5. Select an account and use View selected account details; the dialog shows its balance and recent activity. Profile tab shows visible-account totals, supports editing the display name, and Change password opens the existing password update flow.
6. The statement tab filters history and saves a PDF with reconciled balances.
7. The administrator Live monitor refreshes transaction totals and fraud alerts; a new review status is amber.
8. Filter the alerts and export the current results as CSV and Excel; open each export and verify that filtered rows and exact amounts match the screen.
9. Selecting an alert and saving a review changes its status and records the reviewer.
10. As admin, reverse a successful money movement and confirm the desktop prompt; verify the history, balances, and ledger reconciliation.

The JavaFX interaction test `BankingDesktopUiIT` automates registration, sign-in, and display-name editing. The browser handler test is `WebBankingAppTest`, with a real-browser scenario in `BrowserE2EIT`; service tests verify the shared transaction, statement, analytics, and review services. This checklist covers visual review and remaining manual flows.
