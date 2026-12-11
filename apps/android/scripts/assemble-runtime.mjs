#!/usr/bin/env node
/**
 * Assemble the on-device Host runtime the Android shell boots: a Node build for
 * Android, the `bash` the shell tool spawns, and the published `@deepseek-ai/dsh`
 * package closure the Web profile loads.
 *
 * Generated outputs (never committed):
 *   app/src/main/assets/runtime/node_modules.zip   Host JavaScript tree
 *   app/src/main/assets/runtime/manifest.json      extraction stamp
 *   app/src/main/jniLibs/<abi>/*.so                executables and their libraries
 *
 * Usage: node scripts/assemble-runtime.mjs [--abi arm64-v8a] [--abi x86_64] [--force]
 *
 * Termux supplies bionic builds of Node and bash. Their libraries carry versioned
 * names and a Termux-only run path, so each shipped ELF is renamed to `lib*.so`,
 * given `$ORIGIN` as its run path, and rewritten to name the renamed libraries.
 */
import { spawnSync } from 'node:child_process'
import { createWriteStream, existsSync, mkdirSync, readdirSync, readFileSync, rmSync, statSync, writeFileSync, cpSync } from 'node:fs'
import { dirname, join, resolve } from 'node:path'
import { Readable } from 'node:stream'
import { pipeline } from 'node:stream/promises'
import { fileURLToPath } from 'node:url'
import { deflateRawSync } from 'node:zlib'

const APP_DIR = resolve(dirname(fileURLToPath(import.meta.url)), '..')
const CACHE_DIR = join(APP_DIR, '.runtime-cache')
const ASSET_DIR = join(APP_DIR, 'app/src/main/assets/runtime')
const JNI_DIR = join(APP_DIR, 'app/src/main/jniLibs')

const TERMUX_ROOT = 'https://packages.termux.dev/apt/termux-main'
const TERMUX_PREFIX = 'data/data/com.termux/files/usr'

/** Termux architecture behind each Android ABI this script assembles. */
const ABIS = { 'arm64-v8a': 'aarch64', x86_64: 'x86_64' }

/** Pinned Termux packages: the exact pool paths the runtime is built from. */
const TERMUX_PACKAGES = {
  nodejs: { version: '26.14.0', pool: 'pool/main/n/nodejs' },
  bash: { version: '5.3.20', pool: 'pool/main/b/bash' },
  'libc++': { version: '30', pool: 'pool/main/libc/libc++' },
  openssl: { version: '1:3.6.5', pool: 'pool/main/o/openssl' },
  'c-ares': { version: '1.34.9', pool: 'pool/main/c/c-ares' },
  libicu: { version: '79.1', pool: 'pool/main/libi/libicu' },
  libsqlite: { version: '3.55.0', pool: 'pool/main/libs/libsqlite' },
  zlib: { version: '1.4', pool: 'pool/main/z/zlib' },
  libffi: { version: '3.8.3', pool: 'pool/main/libf/libffi' },
  'libandroid-support': { version: '29-1', pool: 'pool/main/liba/libandroid-support' },
  ncurses: { version: '6.6.20260307+really6.5.20250830', pool: 'pool/main/n/ncurses' },
  readline: { version: '8.3.6', pool: 'pool/main/r/readline' },
  libiconv: { version: '1.19.1', pool: 'pool/main/libi/libiconv' },
}

/** Executables the Host spawns, by Termux name, and the library name they ship under. */
const EXECUTABLES = { node: 'libnode.so', bash: 'libbash.so' }

/**
 * Revision of the shipped Host tree. The app re-unpacks when this changes, so
 * a runtime patch reaches installs that already have an earlier tree.
 */
const RUNTIME_REVISION = 3

const REQUIRE_BUILTIN_PATH = 'node_modules/node-addon-require-builtin/lib/index.js'
const REQUIRE_BUILTIN_MARKER = 'Android has no prebuilt binding'
const REQUIRE_BUILTIN_STUB = `"use strict";
// Android has no prebuilt binding; --expose-internals makes the same ids requireable.
function requireBuiltin(moduleId) {
    return require(moduleId);
}
function isAllowedInternalId() {
    return true;
}
function getBindingInfo() {
    return { backend: "js", exposedInternals: true };
}
const api = { requireBuiltin, isAllowedInternalId, getBindingInfo };
Object.defineProperty(api, "default", { value: api });
module.exports = api;
`

// Android app data denies hard links, so the session-store's exclusive
// publication falls back to rename once the target generation is confirmed
// absent. Two structural edits accompany the block replacement: `rename` is
// imported and added to the default fs internals the store wraps.
const SESSION_PERSISTENCE_PATH = 'node_modules/@deepseek-ai/dsh-session-persistence-jsonl/lib/index.js'
const SESSION_PERSISTENCE_MARKER = 'the target is free'
const SESSION_PERSISTENCE_IMPORT = 'import { link, lstat, mkdir, mkdtemp, open, readFile, readdir, realpath, rm, stat, truncate } from "node:fs/promises";'
const SESSION_PERSISTENCE_IMPORT_PATCHED = 'import { link, lstat, mkdir, mkdtemp, open, readFile, readdir, realpath, rm, rename, stat, truncate } from "node:fs/promises";'
const SESSION_PERSISTENCE_FS_INTERNALS = '\tlstat: (path) => lstat(path),\n\tlink,'
const SESSION_PERSISTENCE_FS_INTERNALS_PATCHED = '\tlstat: (path) => lstat(path),\n\tlink,\n\trename,'
const SESSION_PERSISTENCE_LINK_BLOCK = `\ttry {
\t\tawait internals.fs.link(staged, currentPath);
\t} catch (error) {
\t\t/* v8 ignore else -- a non-collision filesystem error propagates unchanged. */
\t\tif (isEEXIST(error)) return false;
\t\t/* v8 ignore next -- the filesystem error is already complete. */
\t\tthrow error;
\t}`
const SESSION_PERSISTENCE_LINK_BLOCK_PATCHED = `\ttry {
\t\tawait internals.fs.link(staged, currentPath);
\t} catch (error) {
\t\t/* v8 ignore else -- a non-collision filesystem error propagates unchanged. */
\t\tif (isEEXIST(error)) return false;
\t\t/* Android app data rejects hard links, so publish by rename once the target is free. */
\t\tif (error && (error.code === "EACCES" || error.code === "EPERM" || error.code === "ENOTSUP" || error.code === "EOPNOTSUPP" || error.code === "EXDEV")) {
\t\t\ttry {
\t\t\t\tawait internals.fs.lstat(currentPath);
\t\t\t\treturn false;
\t\t\t} catch (_targetAbsent) {
\t\t\t\ttry {
\t\t\t\t\tawait internals.fs.rename(staged, currentPath);
\t\t\t\t} catch (renameError) {
\t\t\t\t\t/* v8 ignore next -- a duplicate publication lost the race before rename. */
\t\t\t\t\tif (isEEXIST(renameError)) return false;
\t\t\t\t\tthrow error;
\t\t\t\t}
\t\t\t\tawait syncDirectory(dirname(currentPath), internals);
\t\t\t\treturn true;
\t\t\t}
\t\t}
\t\tthrow error;
\t}`

// Android app data can reject `rename()` over an existing entry (the per-record
// session metadata is replaced on every update), so the JSON store replaces in
// place after removing the target, then falls back to a direct write.
const STORAGE_ATOMIC_PATH = 'node_modules/@deepseek-ai/dsh-storage-json/lib/index.js'
const STORAGE_ATOMIC_MARKER = 'Android can reject rename over an existing entry'
const STORAGE_ATOMIC_IMPORT = 'import { mkdir, open, readFile, readdir, rename, rm } from "node:fs/promises";'
const STORAGE_ATOMIC_IMPORT_PATCHED = 'import { mkdir, open, readFile, readdir, rename, rm, writeFile } from "node:fs/promises";'
const STORAGE_ATOMIC_BLOCK = '\t\tawait rename(tmp, path);\n\t\tawait fsyncDirectory(dirname(path));'
const STORAGE_ATOMIC_BLOCK_PATCHED = `\t\ttry {
\t\t\tawait rename(tmp, path);
\t\t} catch (renameError) {
\t\t\t/* Android can reject rename over an existing entry; replace in place. */
\t\t\tconst denied = renameError && (renameError.code === "EACCES" || renameError.code === "EPERM" || renameError.code === "EIO" || renameError.code === "EBUSY" || renameError.code === "ENOTSUP" || renameError.code === "EOPNOTSUPP" || renameError.code === "EXDEV");
\t\t\tif (!denied) throw renameError;
\t\t\tawait rm(path, { force: true });
\t\t\ttry {
\t\t\t\tawait rename(tmp, path);
\t\t\t} catch (retryError) {
\t\t\t\tawait writeFile(path, data, "utf8");
\t\t\t\tawait rm(tmp, { force: true });
\t\t\t}
\t\t}
\t\tawait fsyncDirectory(dirname(path));`

const FLOCK_PATH = 'node_modules/@deepseek-ai/node-addon-system/lib/flock.js'
const FLOCK_MARKER = 'Android ships no prebuilt addon'
const FLOCK_STUB = `/** Android ships no prebuilt addon; the app runs one Host process, so the session lock is uncontended. */
import { getSystemErrorName } from 'node:util';
let binding;
function loadBinding() {
    if (binding)
        return binding;
    binding = {
        tryLock(_fd, callback) {
            process.nextTick(callback, 0);
        },
    };
    return binding;
}
`

/** Resolve a helper binary that the sandbox may only expose outside PATH. */
function toolPath(name) {
  const candidates = [process.env[`${name.toUpperCase()}_BIN`], join(process.env.HOME ?? '', '.local/bin', name), `/usr/local/bin/${name}`, `/usr/bin/${name}`]
  return candidates.find(candidate => candidate !== undefined && candidate !== '' && existsSync(candidate)) ?? name
}

function run(command, args, options = {}) {
  const result = spawnSync(command, args, { stdio: ['ignore', 'pipe', 'pipe'], encoding: 'utf8', ...options })
  if (result.status !== 0) throw new Error(`${command} ${args.join(' ')} failed (${result.status}): ${result.stderr || result.stdout}`)
  return result.stdout
}

async function download(url, destination) {
  if (existsSync(destination)) return destination
  const response = await fetch(url)
  if (!response.ok) throw new Error(`GET ${url} failed: ${response.status}`)
  mkdirSync(dirname(destination), { recursive: true })
  await pipeline(Readable.fromWeb(response.body), createWriteStream(destination))
  return destination
}

/**
 * Extract one Termux package into a per-architecture prefix shared by all of
 * them, so `bin` and `lib` hold the complete runtime.
 */
async function extractTermuxPackage(name, arch, prefix) {
  const marker = join(prefix, `.${name}`)
  if (existsSync(marker)) return
  const directory = join(CACHE_DIR, 'termux', `${name}_${arch}`)
  if (!existsSync(join(directory, TERMUX_PREFIX))) {
    const { version, pool } = TERMUX_PACKAGES[name]
    const file = await download(`${TERMUX_ROOT}/${pool}/${name}_${version}_${arch}.deb`, join(CACHE_DIR, 'debs', `${name}_${arch}.deb`))
    mkdirSync(directory, { recursive: true })
    run('ar', ['x', file], { cwd: directory })
    run('tar', ['-xf', join(directory, 'data.tar.xz'), '-C', directory])
  }
  mkdirSync(prefix, { recursive: true })
  cpSync(join(directory, TERMUX_PREFIX), prefix, { recursive: true, force: true })
  writeFileSync(marker, '')
}

/** Read the `NEEDED` and `SONAME` entries of one ELF file. */
function dynamicEntries(file) {
  const output = run('readelf', ['-d', file])
  const needed = [...output.matchAll(/\(NEEDED\)\s+Shared library: \[([^\]]+)\]/g)].map(match => match[1])
  return { needed, soname: output.match(/\(SONAME\)\s+Library soname: \[([^\]]+)\]/)?.[1] }
}

/** Drop a shared-library version suffix: `libicuuc.so.79` becomes `libicuuc.so`. */
function bundledName(library) {
  return library.match(/^(lib.+?\.so)(\.\d+.*)?$/)?.[1] ?? library
}

/** Every Termux library one root library reaches, dependencies before dependents. */
function libraryClosure(roots, termuxLib) {
  const ordered = []
  const seen = new Set()
  const visit = library => {
    if (seen.has(library)) return
    seen.add(library)
    const file = join(termuxLib, library)
    if (!existsSync(file)) return
    for (const dependency of dynamicEntries(file).needed) visit(dependency)
    ordered.push(library)
  }
  for (const root of roots) visit(root)
  return ordered
}

async function assembleAbi(abi, force) {
  const jniAbi = join(JNI_DIR, abi)
  if (!force && existsSync(join(jniAbi, EXECUTABLES.node))) {
    console.log(`[runtime] ${abi}: jniLibs present, skipping`)
    return
  }
  const arch = ABIS[abi]
  const prefix = join(CACHE_DIR, 'prefix', arch)
  for (const name of Object.keys(TERMUX_PACKAGES)) await extractTermuxPackage(name, arch, prefix)
  const bin = join(prefix, 'bin')
  const lib = join(prefix, 'lib')

  rmSync(jniAbi, { recursive: true, force: true })
  mkdirSync(jniAbi, { recursive: true })
  const roots = []
  for (const [executable, bundled] of Object.entries(EXECUTABLES)) {
    const source = join(bin, executable)
    if (!existsSync(source)) throw new Error(`[runtime] ${abi}: ${executable} missing from the Termux packages`)
    cpSync(source, join(jniAbi, bundled))
    roots.push(...dynamicEntries(source).needed)
  }

  const libraries = libraryClosure(roots, lib)
  for (const library of libraries) cpSync(join(lib, library), join(jniAbi, bundledName(library)))
  const renamed = new Map(libraries.filter(library => bundledName(library) !== library).map(library => [library, bundledName(library)]))

  for (const file of readdirSync(jniAbi)) {
    const path = join(jniAbi, file)
    run(toolPath('patchelf'), ['--set-rpath', '$ORIGIN', path])
    const { needed, soname } = dynamicEntries(path)
    for (const [library, bundled] of renamed) {
      if (needed.includes(library)) run(toolPath('patchelf'), ['--replace-needed', library, bundled, path])
    }
    if (soname !== undefined && bundledName(soname) !== soname) run(toolPath('patchelf'), ['--set-soname', bundledName(soname), path])
  }
  console.log(`[runtime] ${abi}: ${readdirSync(jniAbi).length} ELF files staged in jniLibs`)
}

function installHostTree(dshVersion, force) {
  const full = join(CACHE_DIR, 'dsh-full')
  const minimal = join(CACHE_DIR, 'dsh-min')
  if (force) {
    rmSync(full, { recursive: true, force: true })
    rmSync(minimal, { recursive: true, force: true })
  }
  if (!existsSync(join(full, 'node_modules/@deepseek-ai/dsh/package.json'))) {
    mkdirSync(full, { recursive: true })
    writeFileSync(join(full, 'package.json'), `${JSON.stringify({ name: 'dsh-full', private: true, type: 'module' }, null, 2)}\n`)
    console.log(`[runtime] installing @deepseek-ai/dsh@${dshVersion}`)
    run('npm', ['install', `@deepseek-ai/dsh@${dshVersion}`, '--omit=optional', '--omit=dev', '--no-audit', '--no-fund'], { cwd: full, stdio: 'inherit' })
  }
  if (!existsSync(join(minimal, 'node_modules/@deepseek-ai/dsh/package.json'))) {
    const names = new Set(['@deepseek-ai/dsh'])
    for (const bundle of ['dsh-base', 'dsh-web-app']) {
      const patch = join(full, 'node_modules/@deepseek-ai', bundle, 'cordis.patch.yml')
      for (const match of readFileSync(patch, 'utf8').matchAll(/name:\s*'?(@deepseek-ai\/[a-z0-9@/._-]+)'?/g)) names.add(match[1])
    }
    const dependencies = {}
    for (const name of [...names].sort()) {
      const manifest = join(full, 'node_modules', name, 'package.json')
      if (existsSync(manifest)) dependencies[name] = JSON.parse(readFileSync(manifest, 'utf8')).version
    }
    mkdirSync(minimal, { recursive: true })
    writeFileSync(join(minimal, 'package.json'), `${JSON.stringify({ name: 'dsh-runtime', private: true, type: 'module', dependencies }, null, 2)}\n`)
    console.log(`[runtime] installing the Web profile closure (${Object.keys(dependencies).length} packages)`)
    run('npm', ['install', '--omit=optional', '--omit=dev', '--no-audit', '--no-fund'], { cwd: minimal, stdio: 'inherit' })
  }
  return minimal
}

/** Let the session store publish migrated generations on filesystems that reject hard links. */
function patchSessionPersistence(path) {
  if (!existsSync(path)) throw new Error('[runtime] session-persistence lib missing; update the patch')
  const source = readFileSync(path, 'utf8')
  if (source.includes(SESSION_PERSISTENCE_MARKER)) return
  if (!source.includes(SESSION_PERSISTENCE_IMPORT)) throw new Error('[runtime] session-persistence imports changed; update the patch')
  if (!source.includes(SESSION_PERSISTENCE_LINK_BLOCK)) throw new Error('[runtime] session-persistence publish block changed; update the patch')
  if (!source.includes(SESSION_PERSISTENCE_FS_INTERNALS)) throw new Error('[runtime] session-persistence fs internals changed; update the patch')
  writeFileSync(path,
    source
      .replace(SESSION_PERSISTENCE_IMPORT, SESSION_PERSISTENCE_IMPORT_PATCHED)
      .replace(SESSION_PERSISTENCE_LINK_BLOCK, SESSION_PERSISTENCE_LINK_BLOCK_PATCHED)
      .replace(SESSION_PERSISTENCE_FS_INTERNALS, SESSION_PERSISTENCE_FS_INTERNALS_PATCHED))
}

/** Let the JSON store replace records when the filesystem rejects rename over a target. */
function patchStorageAtomic(path) {
  if (!existsSync(path)) throw new Error('[runtime] storage-json lib missing; update the patch')
  const source = readFileSync(path, 'utf8')
  if (source.includes(STORAGE_ATOMIC_MARKER)) return
  if (!source.includes(STORAGE_ATOMIC_IMPORT)) throw new Error('[runtime] storage-json imports changed; update the patch')
  if (!source.includes(STORAGE_ATOMIC_BLOCK)) throw new Error('[runtime] storage-json atomic block changed; update the patch')
  writeFileSync(path, source
    .replace(STORAGE_ATOMIC_IMPORT, STORAGE_ATOMIC_IMPORT_PATCHED)
    .replace(STORAGE_ATOMIC_BLOCK, STORAGE_ATOMIC_BLOCK_PATCHED))
}

/** Replace the native session lock with the single-process stub and drop build-only files. */
function prepareHostTree(minimal) {
  const flock = join(minimal, FLOCK_PATH)
  const source = readFileSync(flock, 'utf8')
  if (!source.includes(FLOCK_MARKER)) {
    const start = source.indexOf('import { createRequire }')
    const end = source.indexOf('/**\n * Attempt an exclusive')
    if (start < 0 || end < 0) throw new Error('[runtime] the flock module layout changed; update the stub')
    writeFileSync(flock, source.slice(0, start) + FLOCK_STUB + source.slice(end))
  }
  const requireBuiltin = join(minimal, REQUIRE_BUILTIN_PATH)
  if (existsSync(requireBuiltin) && !readFileSync(requireBuiltin, 'utf8').includes(REQUIRE_BUILTIN_MARKER)) {
    writeFileSync(requireBuiltin, REQUIRE_BUILTIN_STUB)
  }
  patchSessionPersistence(join(minimal, SESSION_PERSISTENCE_PATH))
  patchStorageAtomic(join(minimal, STORAGE_ATOMIC_PATH))
  let pruned = 0
  // Only a package root's own test and doc directories are build-only; a nested `doc`
  // directory can be imported code, as in the `yaml` package.
  const walk = (directory, packageRoot) => {
    for (const entry of readdirSync(directory, { withFileTypes: true })) {
      const path = join(directory, entry.name)
      if (entry.isDirectory()) {
        if (packageRoot && ['test', 'tests', '__tests__', 'docs', 'doc', 'examples', 'example', '.github'].includes(entry.name)) {
          rmSync(path, { recursive: true, force: true })
          pruned += 1
        } else {
          walk(path, existsSync(join(path, 'package.json')))
        }
      } else if (/\.(map|md|markdown)$/.test(entry.name)) {
        rmSync(path)
        pruned += 1
      }
    }
  }
  walk(join(minimal, 'node_modules'), false)
  console.log(`[runtime] pruned ${pruned} build-only paths`)
}

/** Minimal deflate ZIP writer: the runtime tree is under the 4 GiB and 65,535-entry limits. */
class ZipWriter {
  constructor(target) {
    this.target = target
    this.file = createWriteStream(target)
    this.file.setMaxListeners(0)
    this.offset = 0
    this.central = []
    this.count = 0
  }

  async add(path, name) {
    const bytes = readFileSync(path)
    const compressed = deflateRawSync(bytes, { level: 6 })
    const crc = crc32(bytes)
    const nameBytes = Buffer.from(name, 'utf8')
    const header = Buffer.alloc(30)
    header.writeUInt32LE(0x04034b50, 0)
    header.writeUInt16LE(20, 4)
    header.writeUInt16LE(0x0800, 6)
    header.writeUInt16LE(8, 8)
    header.writeUInt16LE(0, 10)
    header.writeUInt16LE(0x21, 12)
    header.writeUInt32LE(crc, 14)
    header.writeUInt32LE(compressed.length, 18)
    header.writeUInt32LE(bytes.length, 22)
    header.writeUInt16LE(nameBytes.length, 26)
    header.writeUInt16LE(0, 28)
    await this.write(Buffer.concat([header, nameBytes, compressed]))
    this.central.push({ name: nameBytes, crc, compressed: compressed.length, size: bytes.length, offset: this.offset })
    this.offset += 30 + nameBytes.length + compressed.length
    this.count += 1
  }

  write(buffer) {
    return new Promise((resolveWrite, rejectWrite) => {
      if (this.file.write(buffer)) resolveWrite()
      else this.file.once('drain', resolveWrite).once('error', rejectWrite)
    })
  }

  async close() {
    const start = this.offset
    for (const entry of this.central) {
      const header = Buffer.alloc(46)
      header.writeUInt32LE(0x02014b50, 0)
      header.writeUInt16LE(20, 4)
      header.writeUInt16LE(20, 6)
      header.writeUInt16LE(0x0800, 8)
      header.writeUInt16LE(8, 10)
      header.writeUInt16LE(0, 12)
      header.writeUInt16LE(0x21, 14)
      header.writeUInt32LE(entry.crc, 16)
      header.writeUInt32LE(entry.compressed, 20)
      header.writeUInt32LE(entry.size, 24)
      header.writeUInt16LE(entry.name.length, 28)
      header.writeUInt32LE(entry.offset, 42)
      await this.write(Buffer.concat([header, entry.name]))
      this.offset += 46 + entry.name.length
    }
    const end = Buffer.alloc(22)
    end.writeUInt32LE(0x06054b50, 0)
    end.writeUInt16LE(this.count, 8)
    end.writeUInt16LE(this.count, 10)
    end.writeUInt32LE(this.offset - start, 12)
    end.writeUInt32LE(start, 16)
    await this.write(end)
    await new Promise((resolveClose, rejectClose) => this.file.end(error => (error ? rejectClose(error) : resolveClose())))
  }
}

const CRC_TABLE = (() => {
  const table = new Int32Array(256)
  for (let index = 0; index < 256; index += 1) {
    let value = index
    for (let bit = 0; bit < 8; bit += 1) value = value & 1 ? 0xedb88320 ^ (value >>> 1) : value >>> 1
    table[index] = value
  }
  return table
})()

function crc32(bytes) {
  let crc = -1
  for (const byte of bytes) crc = CRC_TABLE[(crc ^ byte) & 0xff] ^ (crc >>> 8)
  return (crc ^ -1) >>> 0
}

async function writeAssetZip(minimal, dshVersion) {
  const target = join(ASSET_DIR, 'node_modules.zip')
  mkdirSync(ASSET_DIR, { recursive: true })
  const entries = []
  const walk = (directory, prefix) => {
    for (const entry of readdirSync(directory, { withFileTypes: true })) {
      const path = join(directory, entry.name)
      const name = prefix === '' ? entry.name : `${prefix}/${entry.name}`
      if (entry.isDirectory()) walk(path, name)
      else entries.push([path, name])
    }
  }
  walk(join(minimal, 'node_modules'), 'node_modules')
  const writer = new ZipWriter(target)
  for (const [path, name] of entries) await writer.add(path, name)
  await writer.close()
  const bytes = statSync(target).size
  const version = `${dshVersion}+android.${RUNTIME_REVISION}`
  writeFileSync(join(ASSET_DIR, 'manifest.json'), `${JSON.stringify({ version, bytes, entries: entries.length }, null, 2)}\n`)
  console.log(`[runtime] wrote ${(bytes / 1e6).toFixed(1)} MB asset zip (${entries.length} files)`)
}

function parseArguments(argv) {
  const abis = []
  let force = false
  for (let index = 0; index < argv.length; index += 1) {
    if (argv[index] === '--abi') abis.push(argv[++index])
    else if (argv[index] === '--force') force = true
    else throw new Error(`unknown argument: ${argv[index]}`)
  }
  if (abis.length === 0) abis.push('arm64-v8a')
  for (const abi of abis) if (ABIS[abi] === undefined) throw new Error(`unknown ABI: ${abi}`)
  return { abis, force }
}

async function main() {
  const { abis, force } = parseArguments(process.argv.slice(2))
  mkdirSync(CACHE_DIR, { recursive: true })
  const workspaceVersion = JSON.parse(readFileSync(join(APP_DIR, '../../package.json'), 'utf8')).version
  const published = run('npm', ['view', `@deepseek-ai/dsh@${workspaceVersion}`, 'version'], { stdio: ['ignore', 'pipe', 'ignore'] }).trim()
  const version = published === '' ? run('npm', ['view', '@deepseek-ai/dsh', 'version']).trim() : workspaceVersion
  if (published === '') console.log(`[runtime] ${workspaceVersion} is unpublished; using the published ${version}`)

  for (const abi of abis) await assembleAbi(abi, force)
  const minimal = installHostTree(version, force)
  prepareHostTree(minimal)
  await writeAssetZip(minimal, version)
}

await main()
