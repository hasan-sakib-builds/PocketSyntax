package com.pockide.environment;

import java.io.File;

/** Starter projects. Each template is a flat list of {relativePath, content} pairs. */
final class Templates {
	private Templates() {}

	static final String[] NAMES = {"HTML + CSS + JS", "Interactive app (todo)", "Java console", "Kotlin console", "Python script", "Blank", "Android app (Java)"};

	static final String[] DESC = {"Three files: page, stylesheet, script", "Todo app with localStorage and a dark card UI", "Single Main.java with main()",
			"Single Main.kt with main()", "main.py with an entry-point guard", "Just a README", "Real Gradle project: opens in Android Studio, targets API 36 for Play"};

	static void create(int index, File dir) {
		if (index == 6) {
			AndroidProject.create(dir);
			return;
		}
		dir.mkdirs();
		String[][] files = files(index);
		for (String[] f : files) Fs.write(new File(dir, f[0]), f[1]);
	}

	static String entry(int index, File dir) {
		return index == 6 ? AndroidProject.entry(dir) : entry(index);
	}

	static String entry(int index) {
		return index <= 1 ? "index.html" : index == 2 ? "src/Main.java" : index == 3 ? "src/Main.kt" : index == 4 ? "main.py" : "README.md";
	}

	private static String[][] files(int i) {
		switch (i) {
			case 0:
				return new String[][]{
					{"index.html", "<!DOCTYPE html>\n<html lang=\"en\">\n<head>\n  <meta charset=\"UTF-8\">\n  <meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\">\n  <title>My Site</title>\n  <link rel=\"stylesheet\" href=\"style.css\">\n</head>\n<body>\n  <h1 id=\"title\">Hello, PocketSyntax!</h1>\n  <button id=\"btn\">Tap me</button>\n  <script src=\"script.js\"></script>\n</body>\n</html>\n"},
					{"style.css", "body {\n  font-family: sans-serif;\n  text-align: center;\n  padding: 2rem;\n}\n\nbutton {\n  padding: 0.6rem 1.2rem;\n  font-size: 1rem;\n}\n"},
					{"script.js", "document.getElementById('btn').addEventListener('click', function () {\n  console.log('button clicked');\n  document.getElementById('title').textContent = 'It works!';\n});\n"}};
			case 1:
				return new String[][]{
					{"index.html", "<!DOCTYPE html>\n<html lang=\"en\">\n<head>\n  <meta charset=\"UTF-8\">\n  <meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\">\n  <title>Todo</title>\n  <link rel=\"stylesheet\" href=\"css/app.css\">\n</head>\n<body>\n  <main class=\"card\">\n    <h1>Todo</h1>\n    <form id=\"form\">\n      <input id=\"input\" placeholder=\"Add a task\" autocomplete=\"off\">\n      <button>Add</button>\n    </form>\n    <ul id=\"list\"></ul>\n  </main>\n  <script src=\"js/app.js\"></script>\n</body>\n</html>\n"},
					{"css/app.css", ":root {\n  --bg: #101418;\n  --card: #1b2128;\n  --fg: #e6e6e6;\n  --accent: #3ddc84;\n}\n\nbody {\n  margin: 0;\n  min-height: 100vh;\n  display: flex;\n  align-items: center;\n  justify-content: center;\n  background: var(--bg);\n  color: var(--fg);\n  font-family: system-ui, sans-serif;\n}\n\n.card {\n  width: min(92vw, 420px);\n  background: var(--card);\n  padding: 1.2rem;\n  border-radius: 14px;\n}\n\nform { display: flex; gap: 8px; }\ninput { flex: 1; padding: 10px; border-radius: 8px; border: 0; }\nbutton { background: var(--accent); border: 0; border-radius: 8px; padding: 10px 14px; }\nli { padding: 8px 0; border-bottom: 1px solid #2a323b; cursor: pointer; }\nli.done { text-decoration: line-through; opacity: 0.5; }\n"},
					{"js/app.js", "const form = document.getElementById('form');\nconst input = document.getElementById('input');\nconst list = document.getElementById('list');\nlet tasks = JSON.parse(localStorage.getItem('tasks') || '[]');\n\nfunction render() {\n  list.innerHTML = '';\n  tasks.forEach((t, i) => {\n    const li = document.createElement('li');\n    li.textContent = t.text;\n    if (t.done) li.classList.add('done');\n    li.onclick = () => { t.done = !t.done; save(); };\n    list.appendChild(li);\n  });\n}\n\nfunction save() {\n  localStorage.setItem('tasks', JSON.stringify(tasks));\n  render();\n}\n\nform.addEventListener('submit', (e) => {\n  e.preventDefault();\n  if (!input.value.trim()) return;\n  tasks.push({ text: input.value.trim(), done: false });\n  input.value = '';\n  save();\n  console.log('tasks:', tasks.length);\n});\n\nrender();\n"}};
			case 2:
				return new String[][]{
					{"src/Main.java", "public class Main {\n    public static void main(String[] args) {\n        System.out.println(\"Hello, Java!\");\n    }\n}\n"}};
			case 3:
				return new String[][]{
					{"src/Main.kt", "fun main() {\n    println(\"Hello, Kotlin!\")\n}\n"}};
			case 4:
				return new String[][]{
					{"main.py", "def main():\n    print(\"Hello, Python!\")\n\n\nif __name__ == \"__main__\":\n    main()\n"}};
			default:
				return new String[][]{{"README.md", "# New project\n"}};
		}
	}
}
