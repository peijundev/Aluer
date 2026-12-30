@echo off
rem Aluer launcher: build and start Aluer main artifact (CLI + GUI in one JAR)
setlocal
cd /d "%~dp0"
call gradlew.bat dist --console=plain -q
if errorlevel 1 exit /b %errorlevel%
java -jar "%~dp0dist\aluer-serverutility.jar" %*
endlocal
