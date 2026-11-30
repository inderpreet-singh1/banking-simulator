# UI Integration Test Results

Captured on 2026-11-07 using the project's supported JDK 17 runtime (`17.0.21`). The combined profile command ran the unit suite and both real-interface integration tests:

```powershell
New-Item -ItemType Directory -Path 'C:\banktmp' -Force | Out-Null
$env:JAVA_TOOL_OPTIONS = '-Djdk.net.unixdomain.tmpdir=C:\banktmp'
.\mvnw.cmd '-Pbrowser-e2e,desktop-e2e' verify
```

The short Unix-domain socket temp path is needed by this Windows runner because the default path causes the JDK selector wakeup socket to fail. It is an environment workaround and does not change project configuration or application behavior.

## Real-browser end-to-end

`BrowserE2EIT.browserCanRegisterOpenAccountConfirmDepositAndEditProfile` passed in Chrome with 0 failures, 0 errors, and 0 skips. It registered a customer, signed in, opened a current account with the entered `100.00` opening balance, cancelled a `20.00` deposit and verified the balance and transaction history were unchanged, confirmed the deposit once, and edited the display name. The final service check observed the expected `120.00` balance.

## JavaFX desktop interaction

`BankingDesktopUiIT.customerCanRegisterSignInAndUpdateProfileFromJavaFx` passed with 0 failures, 0 errors, and 0 skips. It launched the actual JavaFX application on a `Stage`, registered a customer through the login screen, signed in, cancelled a deposit confirmation without changing the balance, confirmed the deposit, exported a statement through the desktop Excel button, opened the resulting `.xlsx` workbook and verified its opening/deposit rows and exact `20.00` amount, then saved a display name and verified the balance and profile through the banking/authentication services.

## Full test run

The combined Maven run completed with **BUILD SUCCESS**: 52 regular tests (including the live HTTP server smoke test), one Chrome browser test, and one JavaFX interaction test; 54 tests total, with 0 failures, 0 errors, and 0 skips. The regular suite also verifies the browser Excel download routes and that generated workbooks preserve exact amounts and keep untrusted values as text. Raw output is in [test-results.txt](test-results.txt). The current coverage artifact includes both UI integration tests.
