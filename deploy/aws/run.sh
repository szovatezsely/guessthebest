#!/bin/sh
# Lambda handler: the Lambda Web Adapter layer runs this during the function's init phase and forwards
# each request to the Ktor server on port 8080 once /api/health answers.
# TieredStopAtLevel=1 trades peak speed for a faster JVM start, which matters more on Lambda.
cd "$(dirname "$0")" || exit 1
exec java -XX:+TieredCompilation -XX:TieredStopAtLevel=1 -cp "lib/*" io.adroit.guessthebest.ApplicationKt
