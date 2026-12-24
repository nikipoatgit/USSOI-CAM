"""Settings of the documentation website. The pages are in the documentation/ folder of each part.

Build it in the root of the repository:
    pip install -r docs/requirements.txt
    sphinx-build -W -c docs . docs/_build
"""

project = "USSOI"
author = "nikipoatgit"
html_show_copyright = False

extensions = ["myst_parser"]
myst_heading_anchors = 3
root_doc = "docs/index"
include_patterns = ["docs/index.md", "*/documentation/*.md", "proto/README.md"]
exclude_patterns = ["docs/_build"]

html_theme = "sphinx_rtd_theme"
html_extra_path = ["index.html"]  # sends visitors of the bare address to the home page
html_static_path = ["style.css"]
html_css_files = ["style.css"]
html_context = {
    "display_github": True,
    "github_user": "nikipoatgit",
    "github_repo": "USSOI-CAM",
    "github_version": "main",
    "conf_py_path": "/",
}
