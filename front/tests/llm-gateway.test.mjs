import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import test from 'node:test'
import ts from 'typescript'

const source = readFileSync(new URL('../lib/llm-gateway.ts', import.meta.url), 'utf8')
const { outputText } = ts.transpileModule(source, { compilerOptions: { module: ts.ModuleKind.ESNext } })
const { needsGatewayKeyConfirmation, resolveDraftKeySourceOrigin } = await import(
  'data:text/javascript;base64,' + Buffer.from(outputText).toString('base64')
)

const firstGateway = 'https://first.example'
const secondGateway = 'https://second.example'
const draftKey = 'draft-key'

test('an unsaved Key keeps its origin across URL edits and requires confirmation on another gateway', () => {
  const originalSource = resolveDraftKeySourceOrigin(firstGateway, '', draftKey, null)
  const sourceAfterUrlEdit = resolveDraftKeySourceOrigin(secondGateway, draftKey, draftKey, originalSource)
  assert.equal(sourceAfterUrlEdit, firstGateway)

  const draft = {
    draftBaseUrl: secondGateway,
    draftApiKey: draftKey,
    savedBaseUrl: '',
    savedApiKey: '',
    keySourceOrigin: sourceAfterUrlEdit,
    confirmedKeyOrigin: null,
  }
  assert.equal(needsGatewayKeyConfirmation(draft), true)
  assert.equal(needsGatewayKeyConfirmation({ ...draft, confirmedKeyOrigin: secondGateway }), false)
  assert.equal(needsGatewayKeyConfirmation({ ...draft, confirmedKeyOrigin: firstGateway }), true)
  assert.equal(needsGatewayKeyConfirmation({ ...draft, draftBaseUrl: firstGateway + '/v2' }), false)
})

test('a Key entered before the URL does not lock onto partial typed hostnames and locks once used', () => {
  let sourceOrigin = resolveDraftKeySourceOrigin('', '', draftKey, null)
  assert.equal(sourceOrigin, null)

  let typedUrl = ''
  for (const ch of firstGateway + '/v1') {
    typedUrl += ch
    sourceOrigin = resolveDraftKeySourceOrigin(typedUrl, draftKey, draftKey, sourceOrigin)
  }
  assert.equal(sourceOrigin, null)
  assert.equal(
    needsGatewayKeyConfirmation({
      draftBaseUrl: typedUrl,
      draftApiKey: draftKey,
      savedBaseUrl: '',
      savedApiKey: '',
      keySourceOrigin: sourceOrigin,
      confirmedKeyOrigin: null,
    }),
    false,
  )

  // Once the key is actually used/saved against firstGateway, switching to secondGateway requires confirmation
  const lockedOrigin = firstGateway
  assert.equal(resolveDraftKeySourceOrigin(secondGateway, draftKey, ' ' + draftKey, lockedOrigin), firstGateway)
  assert.equal(
    needsGatewayKeyConfirmation({
      draftBaseUrl: secondGateway,
      draftApiKey: draftKey,
      savedBaseUrl: '',
      savedApiKey: '',
      keySourceOrigin: lockedOrigin,
      confirmedKeyOrigin: null,
    }),
    true,
  )
  assert.equal(resolveDraftKeySourceOrigin(secondGateway, draftKey, 'replacement-key', lockedOrigin), secondGateway)
  assert.equal(resolveDraftKeySourceOrigin(secondGateway, draftKey, '', lockedOrigin), null)
})

test('a saved Key can use the saved gateway when draft provenance is unavailable', () => {
  const draft = {
    draftBaseUrl: secondGateway,
    draftApiKey: draftKey,
    savedBaseUrl: firstGateway,
    savedApiKey: draftKey,
    keySourceOrigin: null,
    confirmedKeyOrigin: null,
  }
  assert.equal(needsGatewayKeyConfirmation(draft), true)
  assert.equal(needsGatewayKeyConfirmation({ ...draft, draftBaseUrl: firstGateway }), false)
  assert.equal(needsGatewayKeyConfirmation({ ...draft, draftApiKey: '' }), false)
})
