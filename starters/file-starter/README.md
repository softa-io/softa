# File Starter

File Starter provides four core capabilities for developers:
- [Data import](./import)
- [Data export](./export)
- [Document export (Word/PDF)](./document)
- Document signing

This document focuses on developer usage and API-level examples.

## Code Structure

- `excel/export/strategy`: export strategy selection and concrete export implementations
- `excel/export/support`: shared export support components such as data fetch, template resolve, writer, upload, and custom export hooks
- `excel/imports`: import pipeline, handler factory, failure collection, persistence, and custom import hook
- `excel/style`: shared Excel style handlers
- `pdf/`: PDF document generators, Noto font provider, and PDF signing helpers (Word, PDF, signing)
- `word/`: Word document generator

## Dependency
```xml
<dependency>
  <groupId>io.softa</groupId>
  <artifactId>file-starter</artifactId>
  <version>${softa.version}</version>
</dependency>
```

## Requirements
- OSS storage (Minio or other supported providers) for template files and generated files.
- Pulsar is required if you use async import.
- Noto fonts are required for PDF generation (RICH_TEXT templates). Run `sh deploy/install-font.sh` to install.
- Database contains file metadata tables and file-starter tables:
  - Import: ImportTemplate, ImportTemplateField, ImportHistory,
  - Export: ExportTemplate, ExportTemplateField, ExportHistory,
  - Document: DocumentTemplate,
  - Signing: SigningRequest, SigningDocument.

## Configuration
### MQ topics (async import)
```yml
mq:
  topics:
    async-import:
      topic: dev_demo_async_import
      sub: dev_demo_async_import_sub
```

### OSS Configuration
```yml
oss:
  type: minio
  endpoint: http://minio:9000
  access-key: minioadmin
  secret-key: minioadmin
  bucket: dev-demo
```

### Storage Policy
- General path: `modelName/uuid/fileName`
- Multi-tenancy path: `tenantId/modelName/uuid/fileName`

**A model that turns the file module off** (`@Model(enableImportExport = false)`) is refused by every way
in or out of a file — export, export for re-import, import, a document generated from a row — whoever
asks, the platform administrator included, before any permission is asked (`ImportExportSwitch`). These
endpoints name the model in a parameter, so a model whose own endpoints are refused would otherwise still
be reachable here. An export reads an `encrypted` field decrypted, and unmasked — `@DataMask` is on for
the API reads, not for a file — and an import writes through `ModelService`, past the rules a model's own
controller holds.

The same holds for a model reached through the exported one: a field path that crosses it
(`deptId.code`), a one-to-many or many-to-many field onto it, or a pivot that reads it refuses the file. A
generated document refuses such a variable too, but leaves out a one-to-many sub-table it would only have
loaded along. A to-one field on its own still shows the related row's display name.

So softa turns it off for:

- every model that stores a credential in an encrypted field: the four mail server models and
  `SmsProviderConfig` (message-starter), `AiModel` (ai-starter), `DesignAppEnv` (studio-starter);
- `SysDataSource` (metadata-starter), whose database password is stored as it is;
- `UserCredential` (password hashes) and `UserInvitation` (a row written from a file would be a password
  link nobody sent).

demo-app's `SoftaModelsKeptOutOfFilesTest` holds every softa model with an encrypted field, and these, to
the switch. An application's own model that stores a credential sets it the same way.

## A. Data Import
File Starter supports two import modes:
1. Import by configured template (ImportTemplate + ImportTemplateField)
  - Import by configured template (ImportTemplate + ImportTemplateField)
  - supports template download
  - submits uploaded files through the configured template

2. Dynamic mapping import (no template, mapping provided in request)
  - Dynamic mapping import (no template, mapping provided in request)
  - parses the uploaded `.xlsx` workbook in the browser
  - auto-maps workbook headers to model fields using metadata
  - lets the user adjust mappings before submit

### ImportTemplate Configuration Table
| Field | Type | Default | Description |
| --- | --- | --- | --- |
| `name` | String | `null` | Template name |
| `modelName` | String | `null` | Model name to import |
| `sequence` | Integer | `null` | Display order in `listByModel` (ascending; unset sorts last, ties by id) |
| `importRule` | ImportRule | `null` | Import rule: CreateOrUpdate / OnlyCreate / OnlyUpdate |
| `uniqueConstraints` | List<String> | `null` | Unique key fields used by CreateOrUpdate |
| `ignoreEmpty` | Boolean | `null` | Ignore empty values when importing |
| `skipException` | Boolean | `null` | Continue when a row fails |
| `customHandler` | String | `null` | Spring bean name for CustomImportHandler; the handler must name `modelName` in its `supports`, or the import is refused |
| `syncImport` | Boolean | `null` | If true, import runs synchronously; otherwise async |
| `includeDescription` | Boolean | `null` | Whether to include description in template output |
| `country` | String | `null` | Country the template is written for (to-one onto `CountryRegion`); `null` = every country |
| `description` | String | `null` | Description text |
| `importFields` | List<ImportTemplateField> | `null` | Import field list |

### ImportTemplateField Configuration Table
| Field | Type | Default | Description |
| --- | --- | --- | --- |
| `templateId` | Long | `null` | ImportTemplate id |
| `fieldName` | String | `null` | Model field name (supports `deptId.code` relation lookup) |
| `customHeader` | String | `null` | Custom Excel header |
| `sequence` | Integer | `null` | Field order in template |
| `required` | Boolean | `null` | Required field |
| `defaultValue` | String | `null` | Default value (supports `{{ expr }}`) |
| `description` | String | `null` | Description text |

### Checked when saved

An import template is checked against its `modelName` when it is written — by the generic endpoints, the API, a seed or an import of the template itself (`TemplateFieldWriteValidator`, a `ModelWriteValidator`). Before this the fields were strings until someone ran the template, and a wrong one failed the whole import or the template download for whoever ran it:

- `modelName` must be a model of the metadata;
- each `uniqueConstraints` entry is looked up in the target table, so it must be able to stand in a WHERE (`FieldPaths`, `FieldPathUse.FILTER`);
- each column's `fieldName` must pass the importer's own rules (`ImportFieldPaths` — the class the import itself builds its columns with): every segment exists, every one before the last is a relation, the last is stored, at most three segments, and a third only through the row's own one-to-one sub-record;
- the columns taken together (`ImportFieldPaths.checkColumns`, which the import also runs): a relation is imported directly or by lookup, not both (`deptId` beside `deptId.code`), and a sub-record's field is written by one column (`employeeProfileId.idType` beside `employeeProfileId.idType.name`, or `deptId.code` twice).

A field is checked when the write sets it. Moving a template to another model re-checks its unique key and the columns the write keeps — a write that restates the columns as a list has each checked as it is written. A template already broken by a later metadata change can still be edited; its wrong fields are named when they are next set. The columns are checked together whenever a write of the template sets `importFields` — a list or a patch, as the template page saves them — on the columns as the write leaves them: what is stored, with the list or patch laid on top. That is decided before any column is written, because the columns are then created, updated and deleted one batch after another and may pass through a combination neither the old nor the new columns are (a relation imported directly while it is turned into a lookup). A column written on its own — a seed file that lists `ImportTemplateField` rows apart from their template, a direct API call — is checked alone when saved; the combination is checked when the import runs, as it is for a dynamic import, whose columns are chosen then.

### 1. Import By Template (Configured)
1. Configure ImportTemplate and ImportTemplateField

ImportTemplate key fields:
- `name`, `modelName`, `importRule`
- `uniqueConstraints` (for CreateOrUpdate)
- `ignoreEmpty`, `skipException`, `customHandler`, `syncImport`

ImportTemplateField key fields:
- `fieldName`, `customHeader`, `sequence`, `required`, `defaultValue`

Notes:
- Default values in ImportTemplateField support placeholders `{{ expr }}`. Simple variables are resolved from `env`, and expressions are evaluated against `env`.
- If `syncImport = true`, import is executed in-process.
- If `syncImport = false`, an async import message is sent to MQ.

Required columns — what a blank cell (with no `defaultValue`) does:

| Column is | `ignoreEmpty = false` | `ignoreEmpty = true` |
| --- | --- | --- |
| `required` on the template | Refused by the importer | Refused by the importer on a row that **creates**; on a row that **updates** it is dropped and the stored value kept |
| Required on the model only | Refused by the importer (it would be written as null) | Dropped from the row; the ORM refuses a **create** without it, an **update** keeps the stored value |
| Neither | Written as null | Dropped from the row |

- A cell cannot tell a create from an update, so with `ignoreEmpty = true` the importer leaves the model's requiredness to the ORM, which can. That is what lets a file of corrections leave a mandatory column blank to mean "no change".
- A `Failed Reason` is worded for whoever fills the sheet: a date, date-time or time cell that cannot be read says the format it takes, an option cell lists the labels it takes (up to 10 of them), and a row repeating an earlier row's unique key names that row by its number in the sheet and quotes the key as the cells hold it (`Row 2 already has E001 / 2026-12-18 / Check In in this file; only the first one is imported.`), never the ids and codes they resolve to. The reasons, and the result columns, are in the language of the request that started the import; their Chinese is in `i18n/file.zh-CN.json`, keyed by the exact English text.
- The template's own `required` follows the same idea under `ignoreEmpty = true`: the field handler does not refuse the blank cell but notes its header on the row (a transient `__missingRequiredHeaders` entry). `RequiredOnCreateResolver` then runs in `ImportRowPipeline` after the lookups and the in-file duplicate marking, and before the custom handler. It decides create vs update with `ModelService.splitByExistence` on the template's unique key (run on copies, since it writes ids into the rows; case-insensitive code matching included). A creating row gets `The field \`X\` is required` in its `Failed Reason` (or the import aborts with that message when `skipException = false`); an updating row passes. `OnlyCreate` treats every row as a create without a query; `OnlyUpdate` treats none as one — a row whose key matches nothing is refused by the write with that key, which is the error to fix. A row with an incomplete key creates. A row that already failed for another reason gets the required failures appended when it surely creates (incomplete key, or nothing to match on); with a complete key it is not looked up and keeps its own reason. If the batch lookup throws, each row is looked up on its own, and a row whose lookup still throws is left to the write to report — the step never fails the import. The note is removed from every row in that step, so it never reaches the custom handler, the write or the result file. With `ignoreEmpty = false` the cell is refused immediately, as before.
- A create the ORM refuses for a missing value is reported with the importer's own message, naming the column (`The field \`Company Name\` is required`), not the model field.
- The same rule applies to a relation lookup column (`deptId.code`) on a required relation. A OneToOne sub-field never inherits the sub-model's requiredness (see 1.1.1).

### 1.1 Relation Lookup Import (Cascaded Import)
The `fieldName` in ImportTemplateField (or `importFieldDTOList` in dynamic import) supports **dotted-path relation lookup** via `RelationLookupResolver`. Instead of importing a raw FK id, you can import a human-readable business key of the related model, and the system will reverse-lookup the FK id automatically.

**Syntax:** `{fkField}.{businessKey}` — e.g. `deptId.code`, `deptId.name`

> ⚠️ **A dotted path means two different things, decided by the root field's type.** A **ManyToOne /
> to-many** root points at a row that already exists and is shared, so the dotted columns are a
> *business key to look it up by* — described below. A **OneToOne** root is the main row's *own* 1:1
> sub-record, so its dotted columns are that sub-record's *content*, written inline — see
> [1.1.1 Nested OneToOne Import](#111-nested-onetoone-import-cascade-write). Looking a OneToOne group
> up would be meaningless (no row matches "every attribute equal") and fails on the first blank cell,
> since a business key may not contain nulls.

**How it works (ManyToOne / to-many roots):**
1. The system detects dotted-path fields whose root is a ManyToOne or to-many field.
2. Groups them by root FK field (e.g. `deptId.code` and `deptId.name` form one group).
3. Batch-queries the related model by the business key values to resolve FK ids.
4. Writes back the resolved FK id to the root field (`deptId`) and removes the dotted-path columns.

**Rules:**
- Only **single-level** cascade is supported: `deptId.code` ✅, `deptId.companyId.code` ❌
- A direct FK field (e.g. `deptId`) and a lookup field (e.g. `deptId.code`) **must not coexist** in the same template.
- Multiple lookup fields sharing the same root are combined as a composite business key (e.g. `deptId.code` + `deptId.name` together uniquely identify a Department).
- **Matching is exact (after trimming) unless an application widens it.** A to-one lookup can be given other accepted spellings by a `RelationLookupValueAdapter` bean: `supports(relatedModel, lookupFields)` names the groups it serves, `canonicalKeys` receives every distinct tuple of the column group once per import — once per country, which it is given, for a country-partitioned target, since the same spelling may name another row elsewhere — and returns the stored tuple for each spelling it recognises (a number as well as a name, another case, collapsed spacing), and `notFoundMessage` may word the failure for a spelling it leaves unmapped. The rewrite happens before the lookup, so a mapped cell resolves as if the stored value had been typed; anything unmapped — including a value the adapter deliberately refuses, such as an inactive one — is matched as typed and reported as not found. Models without an adapter are unaffected, and dropdowns and exports never consult adapters, so a template still offers and writes the stored values. To-many columns and a one-to-one sub-record's fields are not adapted.
- **Country-partitioned targets resolve in the row's own country.** "Full Time" names a different Employment Type in every country that has one, so a business key on a `@Model(multiCountry)` target is only unique within a country — and the importer's own countries are the wrong domain when one file carries both Singapore and New Zealand employees. `RelationLookupResolver` resolves the row's company reference first (the importing model's field onto `Company` — `legalEntityId` on an employee, `companyId` on a department — whatever the column order), turns it into a country (`CompanyCountryResolver`, cached), buckets the rows by it and queries each bucket with `country = X` on top of the field's own filters. A row naming no company — an update that leaves the company column blank — resolves in the template's own country when the template is written for one (`ImportTemplate.country`): a Singapore template's values are Singapore's. Only a row of a template for every country resolves within the caller's countries, where a name several countries share matches twice and fails the whole file as a duplicate key. A template that looks a partitioned target up by name without carrying a company column logs a warning at detection time (`partitionedLookupsWithoutCompanyColumn` exposes the same list for a template editor): it works for a single-country importer and fails the row as a duplicate key for a multi-country one.
- When all lookup values in a row are empty:
  - If `ignoreEmpty = true`: the FK field is skipped (not written).
  - If `ignoreEmpty = false`: the FK field is explicitly set to `null`.
- When a lookup fails (no matching record found):
  - If `skipException = true`: the row is marked as failed with a reason message.
  - If `skipException = false`: a `ValidationException` is thrown immediately.
  - The reason names the relation by its label, the way the sheet's reader knows the column: `IPA Position not found: Bar Bender`. Several lookup columns name each field and say they must describe one record: `Department not found: code=D1, name=Sales — these must all describe the same Department; …`.
- **A row may name another row of the same file through a many-to-one onto its own model** — an employee's `piEmployeeId.code`, a department's `parentId.code`. The lookup only sees stored rows and runs before any row of the file is written, so such a value used to fail as "Cannot find …" whatever the row order. Now, when it matches nothing stored but matches another row's own values for the same fields (`code`, compared trimmed), it is recorded as an in-file reference (`InFileReferences`, carried on `ImportDataDTO.inFileReferences`) instead of failing, and the file is **written in layers**: rows naming nobody in the file first, then the rows naming them, and so on. Each layer's references are filled from the ids the earlier layers went in under, so a row is inserted with its manager already set — write validators see it — rather than patched afterwards. The rules:
  - Only a plain many-to-one onto the importing model qualifies (not to-many, not one-to-one); every other lookup is unchanged, and a file without such references is written in one go as before.
  - Settled before anything is written, in the preview too: rows naming each other round a loop fail together (`Manager forms a loop within this file: E1 → E2 → E1.`), a row naming itself fails, and a row naming a row that failed fails with that reason (`Manager E1 is a row of this file that was not imported.`), transitively. A target that fails at the write takes its dependants down the same way at the next layer.
  - `skipException = true` commits layer by layer, as it already committed row by row on a failed batch. `skipException = false` writes every layer in one transaction, so the file stays all or nothing.
  - The custom handler still sees the whole file once, and `afterImportData` is called once with every layer's rows.
  - **To the custom handler such a field reads as empty** — the write fills it in later — so a rule that reads it would mistake a department whose parent is in the file for a root. While the handler runs, `InFileReferences.targetOf(row, field)` returns the row of the file that `row` names through `field` (or `null`); a handler whose rules read a self-referencing field must ask it first.

**Which field to look up by.** `LookupKeys.of(relation)` (softa-orm) answers it for a ManyToOne onto any model but a code-as-id master (whose id is already the code a person writes), and serves it as `MetaFieldDTO.lookupFields` so an import screen can default a column naming the relation to `relation.<first>` instead of the bare id. Every field it returns identifies one row on its own; the first is recommended:
1. the related model's first `displayName` field, when a unique index covers it alone (plus `tenantId` on a multi-tenant model) — a name a person writes and an export writes, so a filled-in or exported sheet matches as it is;
2. otherwise its `businessKey`, when one component is left after those the relation's own `filters` pin;
3. then any other field a unique index covers alone.

A name unique only under a parent (a department per parent department) does not count, nor does a composite key with more than one free component — both would match several rows — and a code-as-id master (`CountryRegion`) needs none, its id being the code. The `RelationIdHandler` hint for a bare column filled with a non-id (`map this column to ipaPositionId.name`) suggests the same first field.

#### 1.1.1 Nested OneToOne Import (Cascade Write)

When the root field is **OneToOne**, the related row belongs to the row being imported — `Employee.employeeProfileId` is *this* employee's profile, not a shared one to be found. The dotted columns are therefore folded into a **nested value object** on the root field, which the ORM write pipeline (`XToOneGroupProcessor#processNestedOneToOneRows`) creates or updates inline, in the same transaction.

**Syntax:** identical — `{oneToOneField}.{subField}`, e.g. `employeeProfileId.gender`

**How it works:**
1. Standard field handlers run first, keyed by the dotted path, so sub-values get the same type conversion / option mapping as flat columns (dates parsed, options mapped).
2. Non-blank cells are collected into a nested map under the root field; the dotted columns are removed.
3. On **create**, the sub-record is created and its new id linked back into the FK.
4. On **update** via `createOrUpdate`, the sub-record the main row already points at is reused (its id is read back and carried into the nested object), so the existing row is updated in place rather than replaced and orphaned.

**Rules:**
- **Blank means "keep the existing value"** — blank cells are left out of the nested object, so an update never blanks a field the file did not fill in.
- An **all-blank** group still produces an *empty* object rather than nothing: the sub-record belongs to the main row, so a create must still produce one (the owning FK is typically `required`) and an update simply relinks the existing sub-row.
- `ignoreEmpty` does not apply — it describes whether to null a *reference*, which a sub-record is not.
- No lookup is issued, so there is no "not found" failure mode. Validation errors from the sub-record surface per row like any other write error.

**Example — Template-based import:**

ImportTemplateField configuration:
```
fieldName: "deptId.code"    customHeader: "Department Code"    sequence: 3
fieldName: "name"           customHeader: "Employee Name"      sequence: 1
fieldName: "jobTitle"       customHeader: "Job Title"          sequence: 2
```

Excel file:
| Employee Name | Job Title | Department Code |
| --- | --- | --- |
| Alice | Engineer | D001 |
| Bob | Manager | D002 |

The system will look up `Department` by `code = "D001"` / `"D002"`, resolve the `id`, and write it into `deptId`.

**Example — Dynamic import with relation lookup:**
```bash
curl -X POST http://localhost:8080/import/dynamicImport \
  -F file=@/path/to/employees.xlsx \
  -F 'wizard={
    "modelName":"Employee",
    "importRule":"CreateOrUpdate",
    "uniqueConstraints":"employeeCode",
    "importFieldDTOList":[
      {"header":"Employee Name","fieldName":"name","required":true},
      {"header":"Department Code","fieldName":"deptId.code","required":true},
      {"header":"Job Title","fieldName":"jobTitle"}
    ],
    "syncImport":true
  };type=application/json'
```

2. Download the template file (optional)

Endpoint:
- `GET /ImportTemplate/getTemplateFile?id={templateId}`

This is the blank form of the template's workbook (`ImportTemplateWorkbook`). To change existing records, export them into the same workbook with `POST /export/exportByImportTemplate` (see B.5, Export For Re-import), edit the file, and import it back with this template.

The generated template uses field labels (or `customHeader`) as headers, exactly as declared — the
importer matches columns by header text, so nothing (no `*`) is added to it. The main sheet is styled
by `ImportSheetStyleHandler`:

| Element | Style |
| --- | --- |
| Optional column header | fill `#EEF1F5`, text `#1B1F24` bold Calibri 11pt, 2px (medium) bottom border `#9AA4B2` |
| Required column header | fill `#FFE7C2`, text `#1B1F24` bold Calibri 11pt, 2px (medium) bottom border `#D98A1C` |
| Header row | 32pt high (two wrapped lines), wrapped, vertically centred |
| Header comment | the field's `description`; a required column's comment starts with `Required.` (not repeated when the description already does). No comment on an optional column without a description |
| Data area | white, thin `#DDE1E6` grid — set as the column default styles, keeping a date column's format; the workbook's default font is Calibri 11pt, so typed cells match the template instead of the application's locale default |
| Panes | row 1 frozen |
| Filter | auto-filter on the header row |
| Column width | header length × 1.2 (bold text) + 5 (filter button) characters, clamped to 14–40; a longer header wraps |
| Result file rows | the Failed Reason wraps, and a row grows to the lines its reason needs (estimated from the text's display width against the column width, a CJK character counting as two); the row's other cells are vertically centred |

Option dropdowns and date / time column formats work as before. A column onto `Company` offers only the
companies the template's writes are granted — `getGrantedCompanyIds` for `CREATE`, `UPDATE` or both, by
the import rule — the same way a company picker on a form is narrowed (softa-web README §Record access).
With `includeDescription = true` the
instruction sheet is still added (same header look, no comments / freeze / filter); the header comments
are in addition to it. Exact colours are set as XSSF colours on POI styles after Fesod's own style fill,
because Fesod's `WriteCellStyle` only takes palette indexes; the derived styles are cached per workbook.
Exports keep their own header style (`CommonHeadStyleHandler`).

`POST /ImportTemplate/listByModel?modelName=X` lists the templates offered for a model, ordered by
`sequence` ascending (unset last), then id — sorted in Java, since MySQL and PostgreSQL disagree on where
nulls go. It is narrowed by `ImportTemplateCountryScope` like the other template listings: templates with
no country plus those whose country is one of the caller's countries (`Context.grantedCountries`, falling
back to the caller's own company country); when no country is known it does not narrow. A template of a
model the caller may not import (`PermissionService.hasModelImportGrant`), or of one that turned the file
module off, is left out: the list also holds the templates of the model's child models, whose import is a
permission of its own, and downloading or submitting such a template is refused.

3. Import by template

Endpoint:
- `POST /import/importByTemplate`

Parameters:
- `templateId`: ImportTemplate id
- `file`: Excel file
- `env`: JSON string for environment variables

Example:
```bash
curl -X POST http://localhost:8080/import/importByTemplate \
  -F templateId=1001 \
  -F env='{"deptId": 10, "source": "manual"}' \
  -F file=@/path/to/import.xlsx
```

### 2. Dynamic Mapping Import (No Template)
Endpoint:
- `POST /import/dynamicImport`

This endpoint accepts a `multipart/form-data` payload with:
- `file`: uploaded Excel file
- `wizard`: JSON payload for `ImportWizard`

Key fields:
- `modelName`
- `importRule`: `CreateOrUpdate` | `OnlyCreate` | `OnlyUpdate`
- `uniqueConstraints`: comma-separated field names
- `importFieldDTOList`: header-to-field mappings
- `ignoreEmpty`, `skipException`, `customHandler`, `syncImport`

Example:
```bash
curl -X POST http://localhost:8080/import/dynamicImport \
  -F file=@/path/to/import.xlsx \
  -F 'wizard={
    "modelName":"Product",
    "importRule":"CreateOrUpdate",
    "uniqueConstraints":"productCode",
    "importFieldDTOList":[
      {"header":"Product Code","fieldName":"productCode","required":true},
      {"header":"Product Name","fieldName":"productName","required":true},
      {"header":"Price","fieldName":"price"}
    ],
    "syncImport":true
  };type=application/json'
```

### 3. Import Result and Failed Rows
- Import returns `ImportHistory`.
- **Every** import — successful or not — writes a result file, `<uploaded file name>_Import Result`, and
  stores it on `ImportHistory.failedFileId` (label **Import Result File**; the field keeps its earlier
  name so stored rows and API consumers carry over). It holds **all** rows of the uploaded file in their
  original order, under the template's columns styled as in the template, followed by two columns:
  `Result` (`Success` / `Failed`) and `Failed Reason` (empty on a successful row). The two result headers
  are dark slate (`#5B6B80`, white bold text); `Success` is green `#1E7B34`, `Failed` red `#B42318`, and
  a failed row's reason cell is tinted `#FDECEC`. Header labels and outcome values go through `I18n`.
- The rows come from `ImportDataDTO.sourceRows` — every row as read, the same objects the failure
  collectors move into `failedRows` with a `Failed Reason` — so a row is `Failed` exactly when it carries
  a `Failed Reason`. Handlers keep marking rows with `FileConstant.FAILED_REASON` as before.
- **Imported with a warning.** The custom handler's after-pass (`afterImportData`) works on the written
  rows, which are other objects than the rows the result file lists. What it marks under
  `FileConstant.IMPORT_WARNING` on a row is carried to that row by position once it returns, and the
  result file shows the row as `Imported with warning` (amber `#B54708`, reason cell tinted `#FEF6E7`)
  with the warning in the `Failed Reason` column. A `Failed Reason` set in the after-pass is carried the
  same way, joined after any warning: the row is written by then, and showing it as failed would have
  it imported a second time. The row still counts as a success in the import's statistics and status.
  Before this, both were lost and the row read as a plain success. The same goes for an import row
  processor (§4.1): what its `afterImport` marks, or what it marks in `process` on the rows it writes
  itself, reaches the result file.
- The result file is written after the rows are committed; if writing it fails the import still stands
  (logged, `failedFileId` left empty) rather than reporting a FAILURE for data that landed. An import
  that aborts as a whole (`skipException = false`, or an error outside the rows) has no result file —
  its `errorMessage` says why.
- The import writes its outcome back to its own `ImportHistory` row as the caller; that row belongs to
  whoever started the import (`ModelDefaultScope` `CREATED_BY_SELF`), which is what lets a caller with no
  grant on `ImportHistory` finish their own run instead of leaving it `PROCESSING`.
- Writes made by an import run inside `ImportScope`, so a permission refusal reads "update" for the
  uploader rather than "edit".
- **Columns follow the caller's field permissions** (`ImportFieldAccess`). A column whose field the
  caller may not write — a field of a sensitive field set none of their roles grants, asked of the field
  the column lands on (`empBankAccountId.methodOfPayment` is the bank account's `methodOfPayment`) — is
  left out of the downloaded template, out of the fields `POST /ImportTemplate/listByModel` returns for
  the import dialog, and out of the required checks and the write. A create-or-update template drops a
  column refused for either. A file that still carries such a column (made from another caller's
  template) is read: a row that fills it fails with `You do not have permission to set <header>.`, and
  an empty one is ignored. Admins and consultants are blocked from nothing, so their templates are
  unchanged. Before this, a caller without the set was handed a template requiring a column the save
  then refused — a file that could not succeed either way.
- Import status can be `PROCESSING`, `SUCCESS`, `FAILURE`, `PARTIAL_FAILURE`; a validation run
  (§5) records `VALIDATION_SUCCESS` / `VALIDATION_FAILURE` instead and attaches a result file in the
  **same format**, named `<uploaded file name>_Validation Result` — kept apart by name because a
  validation run writes nothing, so its `Success` means "would pass".
- Failure is per row, not all-or-nothing: rows marked with `Failed Reason` are removed from the batch
  and the rest are written (`PARTIAL_FAILURE`). Only `skipException = false` makes the first bad row
  abort the whole import.
- Every typed column is converted **before** the write, so a bad cell is reported with its column name
  (``Sequence: `abc` is not a whole number. …``). What reaches the ORM unconverted comes back as
  the JDBC/JDK message instead — that was the case for numeric and FK columns until `NumberHandler` /
  `RelationIdHandler` were added, and `For input string: "Branch / Branch"` named nothing at all.
- A relation column mapped by its **bare field name** imports the related row's id. When that id is
  numeric, a non-numeric cell is refused with the lookup path it should have used
  (`… map this column to 'orgType.itemCode'`) — the mistake is easy to make because the value people
  paste is what the detail page shows, and `displayName` joins fields with `" / "`. A code-as-id master
  (`CountryRegion`, `Currency`) is exempt: its id IS the portable code, so a bare column is correct
  there.
- An **option** or **boolean** column takes either the stored code or the label a person sees, in any
  casing — `Technology` or its label, `true` / `false` or `Yes` / `No`. This matters because an export
  writes the label, and an exported file is what people re-import: a column that only accepted the
  stored code would refuse the file the product just produced. Nothing else is accepted; `1` / `0` is
  not a boolean spelling here.

### 4. Custom Import Handler
You can register a Spring bean implementing `CustomImportHandler` and reference it by name in
`ImportTemplate.customHandler` or `ImportWizard.customHandler`.

```java
import io.softa.starter.file.excel.imports.CustomImportHandler;

@Component("productImportHandler")
public class ProductImportHandler implements CustomImportHandler {
    @Override
    public void handleImportData(List<Map<String, Object>> rows, Map<String, Object> env,
                                boolean validateOnly) {
        // custom preprocessing — always runs
        if (!validateOnly) {
            // side effects only: provisioning, outbound calls, sequence allocation
        }
    }
}
```

Contract:
- You may update row values in place.
- You may mark a row failed by writing `FileConstant.FAILED_REASON`.
- Do not add, remove, reorder, or replace row objects.
- Your **checks** run in both modes — they are part of the feedback a validation run produces. Your
  **side effects** must be skipped when `validateOnly` is true; the pipeline can withhold its own
  persistence, not yours.

The two-arg `handleImportData(rows, env)` overload is `@Deprecated(forRemoval = true)` and delegates
with `false`. It exists so an existing implementation still compiles; the pipeline never calls it.

### 4.1 Import Row Processor — every import of a model

`CustomImportHandler` runs only when a template or a wizard names it, so a dynamic import whose wizard
names none writes its rows as read. For a model whose rows must not be written without its own checks,
register an `ImportRowProcessor`: every import of the model passes through it — by template, dynamic,
synchronous or asynchronous, real or validation-only — without being named anywhere. It is the import
counterpart of `ExportRowProcessor`.

```java
@Component
public class LeaveImportProcessor implements ImportRowProcessor {
    // The one model this processor is bound to.
    @Override
    public String modelName() {
        return "LeaveRequestImport";
    }

    // Optional: the rule and key every import of the model runs under, over the template's or wizard's.
    @Override
    public ImportSettings settingsFor(String modelName) {
        return new ImportSettings(ImportRule.ONLY_CREATE, List.of());
    }

    // Optional: the processor writes the data itself; the pipeline writes nothing into the model.
    @Override
    public boolean writesRows(String modelName) {
        return true;
    }

    @Override
    public void process(String modelName, List<Map<String, Object>> rows, Map<String, Object> env,
                        boolean validateOnly) {
        // check each row; fail it with FileConstant.FAILED_REASON; write it unless validateOnly
    }

    // Optional, when the pipeline writes the rows (writesRows false): the work that needs them to exist.
    @Override
    public void afterImport(List<Map<String, Object>> created, List<Map<String, Object>> updated,
                            Map<String, Object> env) {
    }
}
```

- **One per model.** A processor is bound to the model `modelName()` returns, and a model has at most one:
  two bound to the same model, one bound to none, or one bound to a name that is no model of the
  application, stop the application from starting, naming them.
- **Replaces the custom handler.** For a model with a processor, a `customHandler` a template or a wizard
  names is not run, and a WARN says so — the processor does that work, and running both would do it twice.
  A model without a processor runs the handler it is named as before.
- **Order.** The processor runs after the field conversion, the relation lookups and the in-file duplicate
  pass, before failures are collected. The row contract is the custom handler's: change values in place, fail a row by its Failed
  Reason, never add, remove, reorder or replace rows. A thrown exception fails the whole import; what a processor had already committed stays, so one
  that writes answers for its own transactions.
- **Fixed settings.** `settingsFor` returns the import rule and unique key every import of the model runs
  under. They replace what the template or the wizard says — on the import, on its history row, and in the
  in-file duplicate pass — so a file mapped by hand cannot be matched differently. `null` leaves them to the
  template or the wizard. `POST /ImportTemplate/getImportSettings?modelName=` returns them (or `null`) for
  the import dialog to show as set by the import. Like `listByModel`, permission-starter's `EndpointIndex`
  registers it under the model's Import permission, so whoever may import the model may ask. A file that
  leaves out a column of the fixed key is refused as a whole: without it no row could be matched or told
  apart from another of the file.
- **Writing elsewhere.** With `writesRows` true the model only says which columns a file may carry: the
  rows the processor leaves unfailed are what the import counts as imported, and the pipeline does not
  persist them, run a custom handler's after-pass, or look them up in the model's table. Every row is then
  judged as one that creates, and held to the model's required fields as the ORM write would have held it:
  a file leaving out a column the model requires is refused as a whole before any row is processed, and
  every such column is checked as required whatever the template or the wizard marks — so a blank cell
  fails its row whatever the rule, even under `ignoreEmpty`. A required relation stated by several columns
  needs each of them, as they are looked up together as one key. A required column the person may not write
  is refused as such, not as missing; and the downloaded template, or a file exported for re-import, marks
  these columns required as the import will. An auto-numbered field or one with a default
  is not asked of the file, nor is every column of a required one-to-one sub-record; the pipeline fills in
  no default, so the processor supplies it. A row naming a row of the file that failed is failed before the
  processor runs; the rows naming one it fails itself are its own to fail
  (`InFileReferences.targetOf` tells which row of the file another names).
- **After the write.** When the pipeline writes the rows, `afterImport(created, updated, env)` follows, as
  a custom handler's `afterImportData` does: the inserted and the matched rows apart, each carrying its id.
  It is called on a real import only, once the write has succeeded and wrote something — not on a
  validation run, and not when the processor writes the rows itself. The rows are committed by then, so a
  failure there is logged and does not fail the import: make it idempotent.
- A model no processor is bound to imports exactly as before.

### 5. Import vs validate-only — one pipeline, two modes

`/import/validateImport` is a dry run: same checks, nothing written. Both entry points funnel through
the same private `ImportRowPipeline.processRows`, which takes an `ImportMode`:

```
importByTemplate / dynamicImport → syncImport   → importData   → processRows(IMPORT)        → persist
validateImport                   → syncValidate → validateData → processRows(VALIDATE_ONLY)   (no write)
```

`ImportMode` does **not** control whether rows are validated. Field handlers, relation lookup, unique
constraints, the custom handler and failure collection run identically in both modes. The mode is purely
subtractive: `VALIDATE_ONLY` skips `persist`, and is passed to the custom handler so it can skip its own
side effects. Two consequences worth knowing:

- **Sync vs async is a different axis.** `ImportTemplate.syncImport` decides who runs the import (the
  request thread, or an MQ consumer / `@Async`); the async consumer calls the very same `syncImport`
  method. Neither mode nor validation differs between them. The method name means "run an import
  synchronously", not "the sync-mode import".
- **A validation run cannot see model-level errors.** Required fields, type and model constraints are
  raised by `ModelService` at write time, which `VALIDATE_ONLY` never reaches. A file that validates
  clean can still fail per row on a real import.

#### Why the mode is a parameter and not a field on `ImportTemplateDTO`

`skipException`, `importRule`, `uniqueConstraints` all live on that DTO, so the mode looks like it
belongs there too. It does not, for four reasons:

| | |
|---|---|
| **It is not configuration** | Every other field on the DTO has an origin in the `import_template` row (or the wizard's equivalent input). The mode is "which endpoint the caller invoked" — there is no column for it and there should not be. Mixing the two means a reader can no longer tell stored config from per-call intent. |
| **The DTO is the MQ message** | It carries `Context` across the async-import hop. A mode field becomes wire surface for a path where only `IMPORT` is ever legal — and a stray `VALIDATE_ONLY` there would make the consumer write nothing while `import_history` reports success. |
| **A mutable field needs a save/restore dance** | `validateData` already has to set and restore `skipException`. Doing the same for the mode buys the worst failure class available: a stale `VALIDATE_ONLY` silently writes zero rows and still reports success. As an argument it cannot leak between calls. |
| **One decision, one reader** | `persist` is called by `importData`, not from inside `processRows`. As a field the mode would be read in two places to answer one question; as an argument each call site simply states what it is doing. |

The consistent alternative, if it is ever wanted, runs the other way: make the per-run options
(`skipException` included) immutable on the DTO, fixed once at construction. That removes the
save/restore in `validateData` — and only then does the mode have a coherent place to sit alongside them.

## B. Data Export
File Starter supports three export modes:
1. Export by template fields
  - builds candidate fields from current model metadata
  - defaults selected fields to the currently visible table columns
  - lets the user change fields, file name, and sheet name
  - generates `.xlsx` workbooks for front-end initiated exports
2. Export by file template
    - uses an uploaded Excel template file with `{{ field }}` placeholders
    - extracts variables from the template to determine which fields to query
    - generates `.xlsx` workbooks by rendering the template with data

3. Dynamic export
  - exports without a template by providing fields and filters directly in the request

4. Export for re-import (by import template)
  - writes the rows into an import template's own workbook, to be edited and imported back through that template — see [5. Export For Re-import](#5-export-for-re-import-by-import-template)

Built-in export supports three scopes:
- `Selected Rows` uses the current toolbar bulk selection ids
- `Current Page` uses the current page id snapshot, not `pageNumber/pageSize` replay
- `All Filtered Data` reuses current `filters/orders/groupBy/aggFunctions/effectiveDate`

Front-end export is limited to `100000` records for a single request; over-limit scopes are disabled instead of truncated.

**An export reads under the export action's row scope**, which may reach fewer rows than the list (with
permission-starter: only the roles holding export). `POST /export/countExportable?modelName=` with the
scope's `ExportParams` returns how many rows the export would hold, so a dialog can show that number
instead of the list's. It rides on the export permission, like the export endpoints themselves.

`ExportRowProcessor` is a per-model hook every export passes (dynamic and template): it receives the
fetched rows before they are written and may blank or change values — e.g. clearing columns that do not
apply to a row.

Templates are configuration, not the caller's data: an export or import reads its template and the
template's columns past the caller's row scope (under it, these child rows come back empty and the run
fails on a template with no columns). The exported or imported business rows are still read, scoped,
masked and checked as the caller.

### ExportTemplate Configuration Table

### Pivot columns on a dynamic export

`ExportParams.pivot` (a `PivotSpec`) appends one column per key of a related long table — the FTE report's "one column per employment type". The list view renders its pivot from the same declaration, so the sheet and the screen agree by construction: the column set is the key model's whole domain (read through `searchName`, already narrowed to the caller's countries), ordered by group then label and suffixed with the group when the client asks (`Full Time (SG)`); the cell is the source row's value, else `0` when the column's group applies to the row and `—` (`emptyText`) when it does not. The exported rows' group is read through `rowGroupField` — a to-one whose target carries `keyModelGroupField` — in a second, non-display read, because the export rows themselves come back with display names that cannot be joined on. Nothing is stored in pivot shape. See `PivotColumns`.

| Field | Type | Default | Description |
| --- | --- | --- | --- |
| `fileName` | String | `null` | Export file name |
| `sheetName` | String | `null` | Sheet name. In file template mode, the template's sheet of this name is filled, and a name the template does not have is refused; when unset, the first visible sheet that has a placeholder |
| `modelName` | String | `null` | Model name to export |
| `customFileTemplate` | Boolean | `null` | If true, use file template export mode; otherwise use field template mode |
| `fileId` | Long | `null` | Template file id (required when `customFileTemplate = true`) |
| `filters` | Filters | `null` | Default filters |
| `orders` | Orders | `null` | Default orders |
| `customHandler` | String | `null` | Spring bean name for CustomExportHandler |
| `enableTranspose` | Boolean | `null` | Whether to transpose output (not implemented in starter) |

### ExportTemplateField Configuration Table
| Field | Type | Default | Description |
| --- | --- | --- | --- |
| `templateId` | Long | `null` | ExportTemplate id |
| `fieldName` | String | `null` | Model field name (supports cascaded fields like `deptId.name`) |
| `customHeader` | String | `null` | Custom column header |
| `sequence` | Integer | `null` | Field order in export |
| `ignored` | Boolean | `null` | Whether to ignore the field in output |

### Checked when saved

An export template is checked against its `modelName` when it is written (`TemplateFieldWriteValidator`), by the rules the export applies when it runs — `FieldPaths` in softa-orm, which states what the WHERE builder, the ORDER BY builder and the cascaded read accept:

- `modelName` must be a model of the metadata;
- every field of `filters` must be able to stand in a WHERE (`FieldPathUse.FILTER`): through to-one relations, or a to-many one by a sub-query, ending on a stored field;
- every field of `orders` must be able to stand in an ORDER BY (`FieldPathUse.SORT`): through to-one relations only, ending on a stored field;
- each column's `fieldName` must be readable (`FieldPathUse.READ`): through to-one relations only, up to four levels — what the export resolves its headers and values with.

As for import templates, a field is checked when the write sets it, and moving a template to another model re-checks its filters, orders and the columns the write keeps.

### Cascaded Field Export
All three export modes support **cascaded field references** using dotted-path syntax (e.g. `deptId.name`, `deptId.companyId.code`).
This allows exporting fields from related models through ManyToOne/OneToOne associations.

**Syntax:** `{field1}.{field2}` or `{field1}.{field2}.{field3}` (up to 4 levels of cascade)

**How it works:**
1. The ORM layer creates dynamic virtual fields for dotted-path references (via `MetaField.createDynamicField`).
2. The field is split into 2 parts: the root ManyToOne/OneToOne field and the remaining path.
3. The related model is queried with the remaining path as expand fields.
4. For 3+ levels, the process recurses: `deptId.companyId.code` → query `Dept` with field `companyId.code` → query `Company` with field `code`.
5. The resolved value is stored in the row map with the full dotted key (e.g. `deptId.companyId.code`).
6. The column header: a template column's `customHeader` when set; otherwise — and for every column of a dynamic export, which has no `customHeader` — the label of each many-to-one on its path and then the field's: `deptId.name` is `Department › Name`, `employeeId.departmentId.name` is `Employee › Department › Name`. Under the last label alone, the columns of two relations onto one model (a manager's and an HR partner's employee code) would share a header. A one-to-one hop adds nothing: `employeeProfileId.passType` is `Pass Type`, a field of the row's own sub-record. One rule for both modes (`ExportColumnHeaders`); a column that must read otherwise — a fixed outside format's — names its header in `customHeader`.

**Rules:**
- Maximum cascade depth: **4 levels** (`BaseConstant.CASCADE_LEVEL = 4`).
- Each intermediate field must be **ManyToOne or OneToOne** type.
- The last field must be a **stored field** (not dynamic/computed).
- `ConvertType.DISPLAY` is used, so option fields show `label` and relation fields show `displayName`.

**Example — Template export with cascaded fields:**

ExportTemplateField configuration:
```
fieldName: "name"                  customHeader: null           sequence: 1
fieldName: "deptId.name"           customHeader: "Department"   sequence: 2
fieldName: "deptId.managerId.name" customHeader: null           sequence: 3
```

Result Excel columns: `Name | Department | Department › Manager › Name`

**Example — Dynamic export with cascaded fields:**
```bash
curl -X POST 'http://localhost:8080/export/dynamicExport?modelName=Employee' \
  -H 'Content-Type: application/json' \
  -d @- <<'JSON'
{
  "fields": ["name", "deptId.name", "deptId.managerId.name"],
  "filters": ["status", "=", "ACTIVE"],
  "orders": ["name", "ASC"]
}
JSON
```

Result Excel columns: `Name | Department › Name | Department › Manager › Name`

### 1. Export By Template Fields
1. Configure ExportTemplate and ExportTemplateField

ExportTemplate key fields:
- `fileName`, `sheetName`, `modelName`
- `filters`, `orders`, `customHandler`

ExportTemplateField key fields:
- `fieldName`, `customHeader`, `sequence`, `ignored`

2. Export by template

Endpoint:
- `POST /export/exportByTemplate?exportTemplateId={id}`

Request body:
- `ExportParams` (fields, filters, orders, agg, groupBy, limit, effectiveDate)

Example:
```bash
curl -X POST http://localhost:8080/export/exportByTemplate?exportTemplateId=2001 \
  -H 'Content-Type: application/json' \
  -d @- <<'JSON'
{
  "fields": ["id", "name", "code", "status"],
  "filters": ["status", "=", "ACTIVE"],
  "orders": ["createdTime", "DESC"],
  "limit": 200,
  "groupBy": [],
  "effectiveDate": "2026-03-03"
}
JSON
```

### 2. Export By File Template (Upload Template File)
This mode uses an uploaded Excel template file with placeholders like `{{ field }}` or `{{ object.field }}`.
The system extracts variables from the template to decide which fields to query.

To use this mode, set `customFileTemplate = true` and `fileId` to the uploaded template file in ExportTemplate.
The same `exportByTemplate` endpoint is used; the system dispatches to file-template mode automatically based on the `customFileTemplate` flag.

Endpoint:
- `POST /export/exportByTemplate?exportTemplateId={id}`

Example:
```bash
curl -X POST http://localhost:8080/export/exportByTemplate?exportTemplateId=2002 \
  -H 'Content-Type: application/json' \
  -d @- <<'JSON'
{
  "filters": ["status", "=", "ACTIVE"],
  "orders": ["createdTime", "DESC"],
  "limit": 200
}
JSON
```

**File template placeholder syntax:**
- `{{ fieldName }}` — replaced with the field value of each row
- `{{ deptId.name }}` — cascaded field reference (resolved by the ORM layer)
- Each `{{ field }}` is rewritten to Fesod's list placeholder `{.field}` before rendering, as the rows are filled as a list; text around a placeholder in the same cell is kept (`ID-{{ code }}`)
- A field name is dot-separated words of letters, digits and `_`. **No other brace may appear in the filled sheet**: Fesod reads every `{…}` of it as a placeholder, so `Price {USD}`, a mistyped `{{ dept-name }}`, `{{ .x }}`, `{{ }}` or `\{{ code }}` would vanish from the export without a word, and Fesod's own list syntax written by hand (`{.title}`) would be repeated per record and left empty. The export refuses such a sheet and names the cell. Every `{` or `}` outside a `{{ … }}` placeholder counts, an unclosed one included: a literal brace cannot be written in the filled sheet at all, with `\` or otherwise. Other sheets may contain braces
- **Placeholders go on one data row.** Each record fills a row of its own, starting at that row; the rows below it (totals, signatures, notes) move down rather than being written over. Pushing rows down makes Fesod hold the whole workbook in memory, several times what a plain fill takes: measured with 15 columns, 20,000 rows took about 0.7 GB and 7 s against 0.1 GB and 1 s, and 100,000 rows about 2.7 GB against 0.3 GB, slowing to minutes once the heap ran short, so a template with nothing below its data row is filled the plain, streaming way, and **a template with rows below its data row costs that memory on a large export** — keep those to modest row counts. A placeholder on any other row of the sheet — a title such as `Report for {{ deptId.name }}`, or a record laid out over two rows — is refused with the rows named, because it would be repeated per record or written over
- Only the filled sheet is read and rewritten: its placeholders decide the fields queried, and the other sheets (instructions, lookups) are kept as they are. Without `sheetName`, the filled sheet is the first visible one that has a placeholder, so when an instructions sheet in front quotes the `{{ … }}` syntax itself, set `sheetName`. A hidden sheet is filled only when named in `sheetName`: when only a hidden sheet has placeholders, the export is refused and names it. A filled sheet without any placeholder is refused, as is a file that is not an `.xlsx` workbook (an `.xls`, an empty or a damaged file)
- **Formulas and formatting below the data row do not grow with the records.** The rows are inserted at the data row, so a footer `SUM(A2:A2)` on row 3 still adds up the first record only, and a range that reaches down to the footer row itself (`SUM(A2:A3)`) has its end moved along with the footer — `SUM(A2:A5)` after three records, a reference to its own cell. Conditional formatting and data validation stay on the data row and are not copied to the inserted rows, and a merged cell or a formula cell that is not a placeholder (`=A2*B2`) on the data row is on the first record only. Of what sits below the data row, cell contents and formats move down but pictures (a signature, a seal) and data validation do not: a picture stays anchored where it was and ends up over the inserted records, and a validation stays on its original cells, which now hold a record. Totals over the records belong in the report itself or in a sheet of their own

### 3. Dynamic Export
Export without a template by providing fields and filters directly.

Endpoint:
- `POST /export/dynamicExport?modelName={model}&fileName={fileName}&sheetName={sheetName}`

Example:
```bash
curl -X POST 'http://localhost:8080/export/dynamicExport?modelName=Product&fileName=Products&sheetName=Sheet1' \
  -H 'Content-Type: application/json' \
  -d @- <<'JSON'
{
  "fields": ["id", "name", "code", "status"],
  "filters": ["status", "=", "ACTIVE"],
  "orders": ["createdTime", "DESC"],
  "limit": 200,
  "groupBy": [],
  "effectiveDate": "2026-03-03"
}
JSON
```

### 4. Custom Export Handler
You can register a Spring bean implementing `CustomExportHandler` and reference it by name in
`ExportTemplate.customHandler`.

```java
import io.softa.starter.file.excel.export.support.CustomExportHandler;

@Component("productExportHandler")
public class ProductExportHandler implements CustomExportHandler {
    @Override
    public void handleExportData(List<Map<String, Object>> rows) {
        // custom post-processing
    }
}
```

Contract:
- You may update row values in place.
- You should not replace row map objects.

### 5. Export For Re-import (By Import Template)
An import template is the one statement of what an importable sheet of its model looks like — its columns, the key each relation is named by (`departmentId.code`, `jobLevelId.name`), the unique key a row is matched back to its record by, its country and its dropdowns. A dynamic export knows none of that and writes relations by their display names, so its file does not go back in. Exported with the import template, the file needs no mapping on the way back: it is the template's own workbook (`ImportTemplateWorkbook`, the one *Download Template* hands out blank) with the records under the header. See `ImportTemplateExport`.

Endpoints (both on the export action; the service also asks for the import of the model, since such a file is for someone who can import it back):
- `POST /export/listImportTemplates?modelName={model}` — the model's own import templates a file can be exported with for the caller, in display order, each with the file's columns (`header`, `required`), the headers a row is matched by (`matchHeaders`), `ignoreEmpty` and `country`. Empty for a caller who cannot both export and import the model.
- `POST /export/exportByImportTemplate?modelName={model}&importTemplateId={id}` — body `ExportParams` (filters, orders, effective date; `fields` is ignored, the columns are the template's). Returns the file; `ExportHistory.importTemplateId` records the template.

Offered only for a template a row can be matched back through:
- `importRule` is `CreateOrUpdate` or `OnlyUpdate` — exported with `OnlyCreate`, each record would be created again;
- a model without effective-dated versions (`timeline`) — a file for re-import does not carry versions yet;
- a non-empty `uniqueConstraints`, with a column for each of its fields; a relation in the key is covered by a lookup column of it (`companyId` by `companyId.code`);
- no column that names several records (`roleIds.code`) — not written yet.

Each column is read so the cell holds what that column's import takes:
- a dotted column (`departmentId.code`, `employeeProfileId.passType.name`) by its own path — the key it names the relation by;
- a bare to-one column (`currency`) by the related row's id (`currency.id`): the import takes the id there, which for a code-as-id master is its code (`SGD`), not the name a display read gives;
- every other column as an export reads it (`ConvertType.DISPLAY`): an option by its label, a boolean as Yes / No — what the import takes and what the template's dropdowns list.

The caller's view of the template:
- columns the caller may not write are already out of it (`ImportService.getImportTemplateDTO`), as they are out of the blank template;
- an optional column on a sensitive field the caller can never see (`PermissionService.getHiddenSensitiveFields`) is left out of the file — the import reads a file without an optional column and then does not write that field; a required one makes the template unusable for them.

A template written for a country holds only that country's rows, judged as the import judges a row's country: by the company the row names (its first many-to-one onto the company model — `legalEntityId` on an employee; a company anchor joined at query time through its source path), and on the company model by its own `country`. A model naming no company is not filtered.

The workbook's dropdowns and filter cover the records and `5000` rows more (`OptionDropdownHandler`, `ImportSheetStyleHandler.forTemplate(fields, dataRows)`), as a blank template's cover 5000.

Transition: `ExportHistory.importTemplateId` is a new column. Under a `scanner-scope` that covers `io\.softa\.starter\.file\.entity` it is added at boot; an environment with an empty `scanner-scope` adds it by hand before the new jar starts (`ALTER TABLE export_history ADD COLUMN import_template_id BIGINT NULL`, plus its `sys_field` row the way that deployment adds catalog rows).

## C. Document Export (Word/PDF)
Document templates are stored in `DocumentTemplate` and rendered as Word or PDF.

### DocumentTemplate Configuration Table
| Field          | Type | Default | Description |
|----------------| --- | --- | --- |
| `modelName`    | String | required | Model name to fetch data |
| `fileName`     | String | required | Output file name |
| `templateType` | DocumentTemplateType | `WORD` | `WORD`, `RICH_TEXT`, or `PDF` |
| `fileId`       | Long | `null` | Template file id (required for WORD type) |
| `htmlTemplate`  | String | `null` | HTML with `{{ }}` placeholders (required for RICH_TEXT type) |
| `convertToPdf` | Boolean | `null` | Convert WORD output to PDF if true |
| `description`  | String | `null` | Description text |

### Template Types and Generation Pipeline

```
templateType = WORD
  1. Extract variables from .docx via poi-tl (skip # and > plugin tags)
  2. Build SubQueries for OneToMany fields (LoopRowTableRenderPolicy)
  3. Fetch data: modelService.getById(modelName, rowId, fields, subQueries, ConvertType.DISPLAY)
  4. Render .docx via poi-tl (WordFileGenerator)
  5. If convertToPdf=true, convert DOCX to PDF via docx4j
  6. Upload to OSS -> return FileInfo

templateType = RICH_TEXT
  1. Extract {{ }} variables from htmlTemplate (HTML) via PlaceholderUtils
  2. Build SubQueries for OneToMany fields
  3. Fetch data: modelService.getById(modelName, rowId, fields, subQueries, ConvertType.DISPLAY)
  4. Convert {{ }} are rendered to the final HTML via Pebble
  5. Convert HTML to PDF via OpenHTMLToPDF
  6. Upload to OSS -> return FileInfo
```

### WORD Template Syntax
- Uses `{{ variable }}` placeholder syntax.
- Use `{{#fieldName}}` for OneToMany fields rendered as looping table rows via `LoopRowTableRenderPolicy`.
- OneToMany fields are auto-detected from model metadata; SubQueries are built automatically to load related data.
- Date and time fields print as the API writes them: a date-time as `2026-11-12 13:00:40`, a date as `2026-11-12` — not the ISO `2026-11-12T13:00:40`. Looping table rows print them the same way (a `PreRenderDataCastor` on `WordFileGenerator`'s configuration formats every tag's value, after any expression in it has been evaluated).

### RICH_TEXT Template
- `htmlTemplate` stores HTML with `{{ variable }}` placeholders.
- Placeholders are rendered to the final HTML via Pebble.
- Date and time fields print as the API writes them too (`2026-11-12 13:00:40`). A filter still receives the date object, so another format is `{{ hireDate | date("dd/MM/yyyy") }}`.
- The rendered HTML is converted to PDF via OpenHTMLToPDF.

### Endpoint
- `GET /DocumentTemplate/generateDocument?templateId={id}&rowId={rowId}`

Example:
```bash
curl -X GET 'http://localhost:8080/DocumentTemplate/generateDocument?templateId=3001&rowId=10001'
```

### Programmatic API
Besides the REST endpoint (which fetches data by `modelName` + `rowId`), you can also call `DocumentTemplateService` directly with a custom data map:

```java
@Autowired
private DocumentTemplateService documentTemplateService;

// Option 1: Generate by rowId (fetches data from the model automatically)
FileInfo fileInfo = documentTemplateService.generateDocument(templateId, rowId);

// Option 2: Generate by custom data map
Map<String, Object> data = Map.of(
    "name", "Alice",
    "deptId", "Engineering",
    "orderItems", List.of(
        Map.of("productName", "Widget", "quantity", 10),
        Map.of("productName", "Gadget", "quantity", 5)
    )
);
FileInfo fileInfo = documentTemplateService.generateDocument(templateId, data);
```

The returned `FileInfo.url` is a file key's address ending in `?download=1` (softa-web README, File keys): hand it to the client that asked for the document. Code that keeps the result — a flow variable, a mail — keeps `fileInfo.getFileId()`; to mail the document, attach it by its id.

The `generateDocument(templateId, data)` overload skips the model data fetch step and renders the template directly with the provided `Map<String, Object>`. This is useful when:
- The data comes from an external source or custom aggregation.
- You want to render a document from a non-model data structure.

## D. Document Signing
File Starter also provides a lightweight signing flow built on top of `SigningRequest` and `SigningDocument`.

### Signing Model
- `SigningRequest`: signing transaction header, recipient, status, expiration time, and related `SigningDocument` list.
- `SigningDocument`: one signable document under a signing request.

Current implementation stores a compact set of top-level fields on `SigningDocument`:
- business fields: `signingRequestId`, `templateId`, `signSlotCode`, `status`
- generated file fields: `signedImageId`, `signedPdfId`
- signer fields: `signerUserId`, `signerName`, `signedAt`
- audit correlation: `evidenceId`
- full evidence payload: `signatureEvidence` (`JsonNode`)

`signatureEvidence` contains:
- `evidenceId`
- `signSlotCode`
- `clientPayload`
- `resolvedPlacement`
- `resolvedRenderOptions`
- `serverEvidence`
  - `signatureMethod`
  - `signerUserId`, `signerName`
  - `serverSignedAt`
  - `clientIp`, `userAgent`
  - `signatureImageFileId`, `generatedSignedFileId`, `originalTemplateFileId`
  - `originalPdfSha256`, `signatureImageSha256`, `signedPdfSha256`

### Status
`SigningRequestStatus`:
- `Draft`
- `Sent`
- `InProgress`
- `Completed`
- `Cancelled`
- `Expired`

`SigningDocumentStatus`:
- `Pending`
- `InProgress`
- `Completed`

### Sign Endpoint
Endpoint:
- `POST /SigningDocument/sign?id={id}`

Content type:
- `multipart/form-data`

Parts:
- `signatureFile`: handwritten signature image file, usually PNG
- `payload`: JSON payload of `SigningDocumentSignRequest`

Request DTO:
```json
{
  "signSlotCode": "EMPLOYEE_SIGN",
  "placement": {
    "page": 1,
    "x": 120,
    "y": 90,
    "width": 180,
    "height": 64,
    "unit": "PT"
  },
  "evidence": {
    "signatureMethod": "DRAW",
    "clientSignedAt": "2026-03-24T10:15:30+08:00",
    "clientTimeZone": "Asia/Shanghai",
    "consentAccepted": true,
    "consentTextVersion": "v1",
    "signerDisplayName": "Alice",
    "userAgent": "Mozilla/5.0",
    "canvasWidth": 800,
    "canvasHeight": 240
  },
  "renderOptions": {
    "flattenToPdf": true,
    "keepSignatureImage": true,
    "imageScaleMode": "FIT"
  }
}
```

Response DTO:
```json
{
  "signingDocumentId": 9001,
  "status": "Completed",
  "signedFile": {
    "fileId": 701,
    "fileName": "contract_signed_20260324.pdf",
    "fileType": "PDF",
    "url": "https://...",
    "size": 256,
    "checksum": "..."
  },
  "signatureImageFile": {
    "fileId": 700,
    "fileName": "signature.png",
    "fileType": "PNG",
    "url": "https://...",
    "size": 12,
    "checksum": "..."
  },
  "signedAt": "2026-03-24T10:15:32+08:00",
  "evidenceId": "abc123"
}
```

### Signing Rules
The current `sign` flow completes the following steps in one request:
1. Validate current user, recipient, signing request status, and expiration time.
2. Upload the signature image file and persist `signedImageId`.
3. Build the original PDF from `DocumentTemplate`.
4. Resolve signature placement:
   - Prefer `signSlotCode` by locating a PDF form field in the source PDF.
   - Fallback to `placement` if the slot does not exist or the source PDF has no matching field.
5. Stamp the signature image onto the PDF.
6. Upload the signed PDF and persist `signedPdfId`.
7. Persist `signatureEvidence`, `evidenceId`, signer info, and sign timestamp.
8. Update `SigningDocument.status` and refresh `SigningRequest.status`.

### DocumentTemplateSignSlot
`DocumentTemplateSignSlot` stores predefined sign slot configurations for a document template.
Each slot defines a named region where a signature can be placed.

| Field | Type | Description |
| --- | --- | --- |
| `templateId` | Long | Parent DocumentTemplate ID |
| `slotName` | String | Display name for the slot |
| `slotCode` | String | Code used in `signSlotCode` during signing |
| `sequence` | Integer | Order of the slot |
| `placement` | JsonNode | Default placement coordinates (page, x, y, width, height, unit) |
| `description` | String | Description text |

CRUD is available via `POST/GET/PUT/DELETE /DocumentTemplateSignSlot`.

### Placement Resolution
- `signSlotCode` is the recommended mode for template-defined sign slots. The system first tries to locate a matching PDF form field in the source PDF; if not found, it looks up the `DocumentTemplateSignSlot` by code.
- `placement` is the fallback for free positioning.
- Supported placement units:
  - `PT`
  - `PX`
  - `MM`
  - `CM`
  - `IN`

### Current Limitation
The current signing implementation builds the original PDF only from `DocumentTemplate`:
- `DocumentTemplate.fileId` with `PDF` is used directly
- `DocumentTemplate.fileId` with `DOCX` is rendered with empty data and then converted to PDF
- `DocumentTemplate.htmlTemplate` is rendered with empty data and converted to PDF

This means the current implementation is suitable for:
- signing fixed PDF templates
- signing static DOCX or HTML templates without business-row rendering

It does not yet support:
- signing a document that must first be rendered with business row data and then assigned to a `SigningDocument`
