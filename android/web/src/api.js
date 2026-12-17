export async function api(path, body, signal) {
  const options = { cache: 'no-store', signal };
  if (body !== undefined) {
    options.method = 'POST';
    options.headers = { 'Content-Type': 'application/json', 'X-Reeler-Request': '1' };
    options.body = JSON.stringify(body);
  }
  const response = await fetch('/api/' + path, options);
  const value = await response.json();
  if (!response.ok) throw Error(value.error || response.statusText || 'Request failed');
  return value;
}
