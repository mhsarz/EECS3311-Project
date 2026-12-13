# Step 3 — Calculator preflight and Recipe Agent image build

Docker was available on this retry. Both image builds succeeded. The calculator mock preflight passed two inputs in one Java session. The final `java-agent-eval:course` image contains the Recipe Agent JAR.

## 1. Calculator build and staging

Ran in PowerShell from `kuma-eval/`.

```powershell
mvn -f java-example/pom.xml package
Copy-Item java-example/target/my-agent.jar my-agent.jar
New-Item -ItemType Directory -Path results -Force | Out-Null
$hash = (Get-FileHash -LiteralPath 'java-example/target/my-agent.jar').Hash
if ((Get-FileHash -LiteralPath 'my-agent.jar').Hash -ne $hash) { throw 'Calculator JAR copy mismatch' }
"Calculator JAR SHA-256: $hash"
```

Trimmed output. Maven reported overlapping classes and resources during shading, and the build exited successfully.

```text
[INFO] Building kuma-course-eval 1.0.0
[INFO] No tests to run.
[INFO] Replacing original artifact with shaded artifact.
[INFO] BUILD SUCCESS
[INFO] Total time:  7.668 s
Calculator JAR SHA-256: 5ADD22982EE7ACB7B81A84AE9E28056C931FB959779E82C9580CD9236F3FFEB6
```

## 2. Calculator Docker image and mock preflight

Ran in PowerShell from `kuma-eval/`.

```powershell
docker build -t java-agent-eval:course .
$env:PREFLIGHT_MOCK_MODEL = '1'
$env:PREFLIGHT_EXPECTED = '["391","782"]'
docker run --rm -e PREFLIGHT_MOCK_MODEL -e PREFLIGHT_EXPECTED --mount "type=bind,source=$($PWD.Path)/results,target=/results" java-agent-eval:course python preflight.py
```

Trimmed output. Both commands exited 0. Preflight checked the answers `391` and `782`. The tool arguments and result were missing from trace capture.

```text
#12 [7/7] COPY requirement.md my-agent.jar /workspace/
#13 exporting manifest list sha256:f2b7c23ee54ad20cd4ccc425003db59f9d79dc17c0fae7ad6d071a1665001f02 done
#13 naming to docker.io/library/java-agent-eval:course done
Trace spans/models/tools: 2 1 0
Trace reasons: ['trace_attribute_not_allowlisted']
Capture note: executed-tool arguments/result are missing.
Redacted or partial Evidence is not complete capture.
Preflight: execution PASS; 2 Inputs in one Java session
```

## 3. Recipe Agent clean package

Ran in PowerShell from the repository root.

```powershell
mvn clean package
```

Trimmed output. The command exited 0. The repository path is shortened below.

```text
[INFO] Deleting <repo>\target
[INFO] Copying 1 resource from sample-data to target\classes\sample-data
[INFO] Tests run: 365, Failures: 0, Errors: 0, Skipped: 0
[INFO] Building jar: <repo>\target\recipe-agent-0.1.0.jar
[INFO] Building jar: <repo>\target\recipe-agent-0.1.0-jar-with-dependencies.jar
[INFO] BUILD SUCCESS
[INFO] Total time:  16.884 s
```

## 4. Recipe Agent Docker rebuild and verification

Ran in PowerShell from `kuma-eval/`.

```powershell
Copy-Item ../target/recipe-agent-0.1.0-jar-with-dependencies.jar my-agent.jar
$hash = (Get-FileHash -LiteralPath '../target/recipe-agent-0.1.0-jar-with-dependencies.jar').Hash
if ((Get-FileHash -LiteralPath 'my-agent.jar').Hash -ne $hash) { throw 'Recipe Agent JAR copy mismatch' }
"Recipe Agent JAR SHA-256: $hash"
docker build -t java-agent-eval:course .
$expected = (Get-FileHash -LiteralPath 'my-agent.jar').Hash.ToLowerInvariant()
$inImage = docker run --rm --network none --entrypoint sha256sum java-agent-eval:course /workspace/my-agent.jar
$inImage
if (($inImage -split '\s+')[0] -ne $expected) { throw 'Image JAR checksum mismatch' }
'Verified image JAR matches the staged Recipe Agent JAR.'
```

Trimmed output. The rebuilt image and the staged JAR have the same JAR checksum.

```text
Recipe Agent JAR SHA-256: 4A7CE3CD1C433D1FCA0E19C899B7BC6BA0208702B68A26C2FE5FC24B95431126
#11 [7/7] COPY requirement.md my-agent.jar /workspace/
#12 exporting manifest list sha256:55a80dca9145bb2880dd987e7ca11829371e3a1cd4ffd2c208a8d0dd21c6d0d0 done
#12 naming to docker.io/library/java-agent-eval:course done
4a7ce3cd1c433d1fca0e19c899b7bc6ba0208702b68a26c2fe5fc24b95431126  /workspace/my-agent.jar
Verified image JAR matches the staged Recipe Agent JAR.
```

The repository's `.env` was never opened. The preflight used the bundled loopback mock. No model or Kuma API key was used.
