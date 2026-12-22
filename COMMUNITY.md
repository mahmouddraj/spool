# Community picks for Spool's Discover tab

Spool reads `discover.json` in this repo and shows it as "Community picks". Add free, legal audio for kids that other people can put on a Yoto card.

## What can go in

Only audio you are allowed to share and others are allowed to use:

- Public domain recordings and books (for example LibriVox)
- Creative Commons audio, with the licence named
- Podcasts and audio whose makers say it is free to listen to or use
- Your own recordings that you want to share

No ripped music, no paid audiobooks, no copies of Yoto Club or Card Store content, no private links.

## How to add one

Edit `discover.json` and open a pull request. Each shelf has a title and a list of entries:

```json
{
  "version": 1,
  "shelves": [
    {
      "title": "Bedtime",
      "entries": [
        {
          "title": "Name of the item",
          "note": "One line about it, like who reads it",
          "link": "https://archive.org/details/some-item",
          "kind": "link",
          "license": "Public domain"
        }
      ]
    }
  ]
}
```

- `link` must start with `https://`. Internet Archive items, direct audio file links and YouTube links all work.
- Use `"kind": "feed"` when the link is a podcast feed. Spool then lets people pick episodes.
- `license` is required. Entries without one are ignored.
- Check the link works in Spool before you submit it.
