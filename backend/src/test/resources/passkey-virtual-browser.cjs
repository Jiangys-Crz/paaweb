const { chromium } = require(process.env.PASSKEY_PLAYWRIGHT_MODULE || 'playwright');
const readline = require('node:readline/promises');

async function main() {
    const browser = await chromium.launch({executablePath: process.env.PASSKEY_CHROMIUM || undefined, headless:true});
    try {
        const context = await browser.newContext();
        const page = await context.newPage();
        await page.route('https://example.com/**', route => route.fulfill({contentType:'text/html',body:'<!doctype html><title>Passkey test</title>'}));
        await page.goto('https://example.com/');
        const client = await context.newCDPSession(page);
        await client.send('WebAuthn.enable');
        await client.send('WebAuthn.addVirtualAuthenticator', {options:{
            protocol:'ctap2',transport:'internal',hasResidentKey:true,hasUserVerification:true,
            isUserVerified:true,automaticPresenceSimulation:true
        }});
        const lines = readline.createInterface({input:process.stdin});
        for await (const line of lines) {
            const response = await page.evaluate(async ({create,options}) => {
                const publicKey = create ? PublicKeyCredential.parseCreationOptionsFromJSON(options)
                                         : PublicKeyCredential.parseRequestOptionsFromJSON(options);
                const result = create ? await navigator.credentials.create({publicKey}) : await navigator.credentials.get({publicKey});
                return result.toJSON();
            }, JSON.parse(line));
            process.stdout.write(JSON.stringify(response)+'\n');
        }
    } finally { await browser.close(); }
}
main().catch(error=>{console.error(error.message);process.exitCode=1;});
